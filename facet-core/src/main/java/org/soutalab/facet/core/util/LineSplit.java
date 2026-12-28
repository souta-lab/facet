package org.soutalab.facet.core.util;

import java.util.Arrays;

/**
 * The one shared line split for shader source text, so the universal
 * line-break ruling lives in a single place with a single equality
 * corpus instead of being re-scanned per caller.
 *
 * <p>The break set is the regex {@code \R} set exactly: CRLF as one
 * break, or any of LF, VT, FF, CR, NEL, LS, PS. Two trailing rulings
 * exist among callers and both are named here rather than re-derived:
 * {@link #splitUniversalDropTrailing} drops trailing empty lines
 * exactly as {@code String.split} with limit 0 did, and
 * {@link #splitUniversalKeepTrailing} keeps them exactly as a
 * {@code -1} limit split did. Inner empty lines stay under both.
 *
 * <p>Ordinary shader source is LF-only, so a source with no exotic
 * break (anything but LF) splits on the intrinsic {@code indexOf('\n')}
 * walk, with a run of blank lines filled in one step; any exotic break
 * falls back to the in-place universal scan unchanged. Small sources
 * take the universal scan directly, where the exotic-break guards
 * would cost more than the scan they save. No state, no cache: the
 * result is a fresh array of substrings (empty lines share the empty
 * string, which is immutable).
 */
public final class LineSplit {

    private LineSplit() {
    }

    /** Universal breaks, trailing empty lines dropped (limit-0 ruling). */
    public static String[] splitUniversalDropTrailing(String source) {
        return splitUniversal(source, false);
    }

    /** Universal breaks, trailing empty lines kept (limit -1 ruling). */
    public static String[] splitUniversalKeepTrailing(String source) {
        return splitUniversal(source, true);
    }

    private static String[] splitUniversal(String source, boolean keepTrailing) {
        int length = source.length();
        if (length < 96 || hasExoticBreak(source)) {
            return splitUniversalScan(source, keepTrailing);
        }
        String[] lines = new String[Math.max(4, length / 32)];
        int count = 0;
        int start = 0;
        int lastNonEmpty = -1;
        while (true) {
            int at = source.indexOf('\n', start);
            if (at < 0) {
                if (count == lines.length) {
                    lines = Arrays.copyOf(lines, count * 2);
                }
                lines[count] = start == length ? "" : source.substring(start);
                if (start < length) {
                    lastNonEmpty = count;
                }
                count++;
                break;
            }
            if (at == start) {
                // A run of blank lines: fill the empties in one step
                // instead of one indexOf call per empty line.
                int end = start + 1;
                while (end < length && source.charAt(end) == '\n') {
                    end++;
                }
                int run = end - start;
                while (count + run > lines.length) {
                    lines = Arrays.copyOf(lines, lines.length * 2);
                }
                Arrays.fill(lines, count, count + run, "");
                count += run;
                start = end;
                continue;
            }
            if (count == lines.length) {
                lines = Arrays.copyOf(lines, count * 2);
            }
            lines[count] = source.substring(start, at);
            lastNonEmpty = count;
            count++;
            start = at + 1;
        }
        int kept = keepTrailing ? count : lastNonEmpty + 1;
        return kept == lines.length ? lines : Arrays.copyOf(lines, kept);
    }

    private static boolean hasExoticBreak(String source) {
        return source.indexOf('\r') >= 0 || source.indexOf('\u000b') >= 0
            || source.indexOf('\f') >= 0 || source.indexOf('\u0085') >= 0
            || source.indexOf('\u2028') >= 0 || source.indexOf('\u2029') >= 0;
    }

    // The universal scan: count the kept segments, then fill an exact
    // array. CRLF is one break; under the drop ruling the kept count
    // ends at the last non-empty segment, so an all-break source is
    // the empty array and the empty source is one empty line.
    private static String[] splitUniversalScan(String source, boolean keepTrailing) {
        int length = source.length();
        int segment = 0;
        int lastNonEmpty = -1;
        int start = 0;
        boolean anyBreak = false;
        for (int i = 0; i < length; i++) {
            int width = lineBreakWidth(source, i);
            if (width > 0) {
                anyBreak = true;
                if (i > start) {
                    lastNonEmpty = segment;
                }
                segment++;
                i += width - 1;
                start = i + 1;
            }
        }
        if (!anyBreak) {
            return new String[] {source};
        }
        if (start < length) {
            lastNonEmpty = segment;
        }
        int count = keepTrailing ? segment + 1 : lastNonEmpty + 1;
        String[] lines = new String[count];
        int line = 0;
        start = 0;
        for (int i = 0; i < length && line < count; i++) {
            int width = lineBreakWidth(source, i);
            if (width > 0) {
                lines[line++] = source.substring(start, i);
                i += width - 1;
                start = i + 1;
            }
        }
        if (line < count) {
            lines[line] = source.substring(start, length);
        }
        return lines;
    }

    // Width of the \R break at index, or 0: LF, VT, FF, NEL, LS
    // and PS are one char, CR is one, and CRLF is two as one break.
    private static int lineBreakWidth(String source, int index) {
        char c = source.charAt(index);
        if (c == '\r') {
            return index + 1 < source.length() && source.charAt(index + 1) == '\n' ? 2 : 1;
        }
        return c == '\n' || c == '\u000b' || c == '\f' || c == '\u0085'
            || c == '\u2028' || c == '\u2029' ? 1 : 0;
    }
}

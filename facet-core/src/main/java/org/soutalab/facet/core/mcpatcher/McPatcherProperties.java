package org.soutalab.facet.core.mcpatcher;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The MCPatcher {@code .properties} grammar, read the Facet-native way.
 *
 * <p>MCPatcher/OptiFine resource packs describe CTM, CIT, custom colours and
 * friends in flat {@code key=value} files. The meaning of that grammar is
 * public and stable; what Facet must not do is copy another renderer's
 * internal layout for it. This class is therefore only the lexical layer:
 * an insertion-ordered, duplicate-aware map with the grammar's own quirks
 * (both {@code =} and {@code :} separate, {@code #}/{@code !} comment,
 * backslash line continuation, later duplicate keys win for single reads
 * while every value stays reachable for list reads). Semantic rules
 * ({@link CtmRule}, {@link CitRule}) sit on top of it.</p>
 *
 * <p>Pure value type: no Minecraft, no I/O beyond the supplied reader, so
 * the whole grammar is contract-testable without a running game.</p>
 */
public final class McPatcherProperties {

    private final Map<String, List<String>> values;

    private McPatcherProperties(Map<String, List<String>> values) {
        // Freeze the table the parser built: asMap() wrapped only the outer
        // map, so its inner lists stayed the parser's live ArrayLists and a
        // caller could add, clear or reorder one through asMap().get(key),
        // rewriting get()/getAll()/tokens() and every rule built from this
        // instance afterwards - getAll() already refused the same write.
        // Copying each list once here keeps file order and contents, and
        // makes both accessors hand out only immutable views.
        Map<String, List<String>> frozen = new LinkedHashMap<>(values.size());
        values.forEach((key, list) -> frozen.put(key, List.copyOf(list)));
        this.values = Collections.unmodifiableMap(frozen);
    }

    public static McPatcherProperties parse(String text) {
        try {
            return parse(new StringReader(text));
        } catch (IOException e) {
            throw new IllegalStateException("StringReader cannot fail", e);
        }
    }

    public static McPatcherProperties parse(Reader reader) throws IOException {
        Map<String, List<String>> map = new LinkedHashMap<>();
        BufferedReader in = new BufferedReader(reader);
        StringBuilder logical = new StringBuilder();
        boolean continuing = false;
        String line;
        boolean firstLine = true;
        while ((line = in.readLine()) != null) {
            if (firstLine) {
                firstLine = false;
                // A UTF-8 BOM (Windows editors and PowerShell's utf8 encoding
                // write one) is not part of the first key or comment marker;
                // trim() does not remove it, so strip it here or the first
                // key (often method=/type=) is corrupted and the rule dropped.
                if (line.startsWith("\uFEFF")) {
                    line = line.substring(1);
                }
            }
            if (!continuing) {
                // Blank/comment test on the first non-padding character
                // in place, instead of materialising the trimmed copy of
                // every physical line just to look at its first char:
                // the trimmed line is empty exactly when the line is all
                // ASCII padding, and its first character is the first
                // non-padding one (an escaped trailing space only stops
                // the trailing trim, never moves that first character).
                int first = 0;
                while (first < line.length() && isAsciiWhitespace(line.charAt(first))) {
                    first++;
                }
                if (first == line.length() || line.charAt(first) == '#' || line.charAt(first) == '!') {
                    continue;
                }
                if (!endsWithOddBackslashes(line)) {
                    // The common single-line entry: emit it straight from
                    // the physical line instead of round-tripping it
                    // through the continuation builder and its toString()
                    // copy. The builder is empty whenever no continuation
                    // is open, so nothing is skipped.
                    emit(map, line);
                    continue;
                }
                logical.append(line, 0, line.length() - 1);
                continuing = true;
                continue;
            }
            int pieceStart = 0;
            while (pieceStart < line.length() && isAsciiWhitespace(line.charAt(pieceStart))) {
                pieceStart++;
            }
            if (endsWithOddBackslashes(line)) {
                logical.append(line, pieceStart, line.length() - 1);
                continue;
            }
            logical.append(line, pieceStart, line.length());
            continuing = false;
            emit(map, logical.toString());
            logical.setLength(0);
        }
        if (logical.length() > 0) {
            emit(map, logical.toString());
        }
        return new McPatcherProperties(map);
    }

    private static void emit(Map<String, List<String>> map, String logicalLine) {
        // Scan the logical line by bounds instead of copying it three
        // more times (the trimmed line, then each side of the separator,
        // then each side trimmed again): only the final key and value
        // are cut out, once each. The escaped-trailing-space backslash
        // count stays inside the side being trimmed, exactly as it did
        // inside that side's substring - a backslash before the
        // separator never makes a value-side space escaped.
        int start = 0;
        while (start < logicalLine.length() && isAsciiWhitespace(logicalLine.charAt(start))) {
            start++;
        }
        int end = trimmedEnd(logicalLine, start, logicalLine.length());
        if (start >= end) {
            return;
        }
        int sep = -1;
        for (int i = start; i < end; i++) {
            char c = logicalLine.charAt(i);
            if (c == '\\') {
                // A backslash escapes the next character, so \= \: and "\ " stay in the key.
                i++;
                continue;
            }
            if (c == '=' || c == ':' || isAsciiWhitespace(c)) {
                // '=' / ':' separate, and so does whitespace ("key value").
                sep = i;
                break;
            }
        }
        final int keyStart;
        final int keyEnd;
        final int valueStart;
        final int valueEnd;
        if (sep < 0) {
            keyStart = start;
            keyEnd = end;
            valueStart = end;
            valueEnd = end;
        } else if (logicalLine.charAt(sep) == '=' || logicalLine.charAt(sep) == ':') {
            keyStart = start;
            keyEnd = trimmedEnd(logicalLine, start, sep);
            valueStart = trimmedStart(logicalLine, sep + 1, end);
            valueEnd = trimmedEnd(logicalLine, sep + 1, end);
        } else {
            // whitespace separator: skip whitespace, plus an optional '=' or ':' separator
            // (standard .properties "key = value" / "key : value" form).
            keyStart = start;
            keyEnd = trimmedEnd(logicalLine, start, sep);
            int j = sep;
            while (j < end && isAsciiWhitespace(logicalLine.charAt(j))) {
                j++;
            }
            if (j < end && (logicalLine.charAt(j) == '=' || logicalLine.charAt(j) == ':')) {
                j++;
                while (j < end && isAsciiWhitespace(logicalLine.charAt(j))) {
                    j++;
                }
            }
            valueStart = j;
            valueEnd = trimmedEnd(logicalLine, j, end);
        }
        if (keyStart >= keyEnd) {
            return;
        }
        String key = logicalLine.substring(keyStart, keyEnd);
        String value = valueStart >= valueEnd ? "" : logicalLine.substring(valueStart, valueEnd);
        map.computeIfAbsent(unescape(key), k -> new ArrayList<>()).add(unescape(value));
    }

    /** First index at or after {@code from} that is not ASCII padding, capped at {@code to}. */
    private static int trimmedStart(String s, int from, int to) {
        int start = from;
        while (start < to && isAsciiWhitespace(s.charAt(start))) {
            start++;
        }
        return start;
    }

    /**
     * End of {@code s[from, to)} with unescaped trailing ASCII padding
     * removed: trimming stops at a whitespace character preceded by an
     * odd number of backslashes counted only back to {@code from}.
     */
    private static int trimmedEnd(String s, int from, int to) {
        int end = to;
        while (end > from && isAsciiWhitespace(s.charAt(end - 1)) && !isEscaped(s, from, end - 1)) {
            end--;
        }
        return end;
    }

    /**
     * Trims plain ASCII padding, but an escaped
     * trailing space is part of the key or value (the standard
     * .properties grammar preserves it), so trimming stops at a
     * whitespace character preceded by an odd number of backslashes
     * instead of dropping it and leaving the backslash behind.
     */
    private static String trimUnescapedPadding(String s) {
        // ASCII whitespace only: a control pad (FS/GS/...) is not
        // properties padding, so it stays in the key/value and the
        // entry does not land as the canonical spelling, like an
        // em-space pad already does.
        int start = trimmedStart(s, 0, s.length());
        int end = trimmedEnd(s, 0, s.length());
        return start >= end ? "" : s.substring(start, end);
    }

    private static boolean isEscaped(String s, int index) {
        return isEscaped(s, 0, index);
    }

    private static boolean isEscaped(String s, int from, int index) {
        int backslashes = 0;
        for (int i = index - 1; i >= from && s.charAt(i) == '\\'; i--) {
            backslashes++;
        }
        return (backslashes & 1) == 1;
    }

    // ASCII whitespace only (the \s set tokens() splits on):
    // Character.isWhitespace also separates on Unicode spaces and
    // FS-GS-RS-US controls, so a key separated by an em space would
    // land while the same character inside a value stays put.
    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\f' || c == '\r';
    }

    private static boolean endsWithOddBackslashes(String s) {
        int n = 0;
        for (int i = s.length() - 1; i >= 0 && s.charAt(i) == '\\'; i--) {
            n++;
        }
        return (n & 1) == 1;
    }

    /** The grammar's escape spellings: \\, \n, \t, \r, \f, \:, \= and unicode. */
    static String unescape(String s) {
        if (s.indexOf('\\') < 0) {
            return s;
        }
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 >= s.length()) {
                out.append(c);
                continue;
            }
            char n = s.charAt(++i);
            switch (n) {
                case 'n' -> out.append('\n');
                case 't' -> out.append('\t');
                case 'r' -> out.append('\r');
                case 'f' -> out.append('\f');
                case 'u' -> {
                    // Exactly four hex digits: Integer.parseInt would also
                    // accept a leading sign, decoding a garbled escape to a
                    // character the pack never wrote.
                    if (i + 4 < s.length() && isHex(s, i + 1, i + 5)) {
                        // The four digits are already validated in place;
                        // parse them from bounds instead of copying them
                        // out into a substring first.
                        out.append((char) Integer.parseInt(s, i + 1, i + 5, 16));
                        i += 4;
                    } else {
                        out.append('u');
                    }
                }
                default -> out.append(n);
            }
        }
        return out.toString();
    }

    private static boolean isHex(String s, int from, int to) {
        for (int i = from; i < to; i++) {
            char c = s.charAt(i);
            boolean ok = c >= '0' && c <= '9' || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /** Last value wins, mirroring how the grammar's own loaders resolve duplicates. */
    public String get(String key) {
        List<String> v = values.get(key);
        return v == null || v.isEmpty() ? null : v.get(v.size() - 1);
    }

    public String get(String key, String fallback) {
        String v = get(key);
        return v == null ? fallback : v;
    }

    public List<String> getAll(String key) {
        List<String> v = values.get(key);
        return v == null ? List.of() : Collections.unmodifiableList(v);
    }

    public boolean contains(String key) {
        return values.containsKey(key);
    }

    /** Whitespace-split tokens of the (last) value; empty list when absent/blank. */
    public List<String> tokens(String key) {
        String v = get(key);
        if (v == null) {
            return List.of();
        }
        String text = trimUnescapedPadding(v);
        if (text.isEmpty()) {
            return List.of();
        }
        // Scan the token runs in place instead of split("\\s+"), which
        // compiled the regex (and a matcher and the token array) on
        // every call, after trimming the value a second time to test
        // it for emptiness. The trimmed text never starts with ASCII
        // whitespace, so the split tokens are exactly its maximal
        // non-whitespace runs: interior runs are one separator, a
        // trailing run (an escaped trailing space the trim kept)
        // yields no trailing empty token, and Unicode spaces and
        // controls stay inside a token, as \s already left them.
        List<String> tokens = new ArrayList<>();
        int start = -1;
        for (int i = 0; i < text.length(); i++) {
            if (isAsciiWhitespace(text.charAt(i))) {
                if (start >= 0) {
                    tokens.add(text.substring(start, i));
                    start = -1;
                }
            } else if (start < 0) {
                start = i;
            }
        }
        if (start >= 0) {
            tokens.add(text.substring(start));
        }
        return Collections.unmodifiableList(tokens);
    }

    public int getInt(String key, int fallback) {
        String v = get(key);
        if (v == null) {
            return fallback;
        }
        // Read the value from its trim bounds in place instead of
        // materialising the trimmed copy, then a second copy dropping
        // a leading - just to scan the digits: the bounds are exactly
        // trimUnescapedPadding's, so escaped padding is ruled the
        // same way.
        int start = trimmedStart(v, 0, v.length());
        int end = trimmedEnd(v, 0, v.length());
        // Plain integers only: Integer.parseInt alone also accepts a
        // leading + and non-ASCII digits (Arabic-Indic, fullwidth),
        // landing each as the canonical value instead of falling back
        // like other garbled values. Optional - then ASCII digits
        // only; plain forms (5, 05, -3, -0) and overflow fallback are
        // unchanged. Accumulate the magnitude in the digit scan
        // itself (#1822) instead of validating the digits and then
        // letting parseInt walk them again, throwing on overflow:
        // the capped long cannot wrap however many digits follow,
        // long leading zeros still land, and past the negative
        // bound the fallback is already decided - a garbled tail
        // falls back too - so the scan can stop there; a positive
        // magnitude of exactly that bound is one past the maximum
        // and falls back at the end.
        boolean negative = start < end && v.charAt(start) == '-';
        int digits = negative ? start + 1 : start;
        if (digits >= end) {
            return fallback;
        }
        long magnitude = 0;
        for (int i = digits; i < end; i++) {
            char c = v.charAt(i);
            if (c < '0' || c > '9') {
                return fallback;
            }
            magnitude = magnitude * 10 + (c - '0');
            if (magnitude > 2_147_483_648L) {
                return fallback;
            }
        }
        if (!negative && magnitude > 2_147_483_647L) {
            return fallback;
        }
        return negative ? (int) -magnitude : (int) magnitude;
    }

    public boolean getBoolean(String key, boolean fallback) {
        String v = get(key);
        return v == null ? fallback : parseBoolean(v, fallback);
    }

    // Match the six fixed spellings in place over the value's
    // trimUnescapedPadding bounds instead of materialising the
    // trimmed copy and its Locale.ROOT lower-cased copy on every
    // call just to switch on them. ASCII-only folding keeps the
    // same rulings: the only non-ASCII codepoint whose ROOT
    // lower-case is a plain ASCII letter is the Kelvin sign (to
    // 'k'), and no spelling contains 'k', so long-s, dotless-i,
    // dotted-capital-I, fullwidth and Greek-omicron spellings
    // still miss and take the fallback, as do control pads (the
    // bounds strip ASCII whitespace only, and an escaped trailing
    // space still stops the trailing trim).
    static boolean parseBoolean(String v, boolean fallback) {
        int start = 0;
        while (start < v.length() && isAsciiWhitespace(v.charAt(start))) {
            start++;
        }
        int end = v.length();
        while (end > start && isAsciiWhitespace(v.charAt(end - 1)) && !isEscaped(v, end - 1)) {
            end--;
        }
        if (matchesAsciiIgnoreCase(v, start, end, "true")
                || matchesAsciiIgnoreCase(v, start, end, "on")
                || matchesAsciiIgnoreCase(v, start, end, "yes")) {
            return true;
        }
        if (matchesAsciiIgnoreCase(v, start, end, "false")
                || matchesAsciiIgnoreCase(v, start, end, "off")
                || matchesAsciiIgnoreCase(v, start, end, "no")) {
            return false;
        }
        return fallback;
    }

    private static boolean matchesAsciiIgnoreCase(String s, int start, int end, String word) {
        if (end - start != word.length()) {
            return false;
        }
        for (int i = 0; i < word.length(); i++) {
            char c = s.charAt(start + i);
            if (c >= 'A' && c <= 'Z') {
                c = (char) (c + ('a' - 'A'));
            }
            if (c != word.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    public Map<String, List<String>> asMap() {
        return Collections.unmodifiableMap(values);
    }
}

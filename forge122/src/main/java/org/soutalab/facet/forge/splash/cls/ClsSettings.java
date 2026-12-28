package org.soutalab.facet.forge.splash.cls;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

record ClsSettings(boolean enabled, String root, List<String> random, int fps) {

    ClsSettings {
        // parse() is the one producer and only ever freezes this shape:
        // a non-null root (an empty one stays legal - the loader reads
        // it as a missing screen), a frozen random list capped at 128
        // non-empty entries, and an fps clamped to 2..300. Direct
        // construction froze the rest unchecked: a null root died
        // unnamed in the loader, a retained random list could be
        // rewritten after the settings froze, and fps 0 divided by
        // zero in the splash interval. Refuse each by name here.
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(random, "random");
        if (random.size() > 128) {
            throw new IllegalArgumentException(
                    "random must hold at most 128 entries: " + random.size());
        }
        for (String entry : random) {
            if (entry == null || entry.isEmpty()) {
                throw new IllegalArgumentException(
                        "random entries must not be null or empty");
            }
        }
        random = List.copyOf(random);
        if (fps < 2 || fps > 300) {
            throw new IllegalArgumentException("fps must be 2..300: " + fps);
        }
    }

    // Perf seat 409 (under #1822): parse split the whole config into a
    // line array with a copy per line, stripped a second copy of every
    // line, then cut key and value substrings and stripped copies of
    // those, and ran a regex matcher on every non-list line. Lines are
    // now scanned by bounds in the config itself: the strip, the
    // random_configs opener, the key match and the boolean/fps value
    // grammars all read in place, and only a minted root or random
    // entry is copied out. Rulings are the old ones exactly, including
    // every \R line-break spelling, ASCII-only stripping (a Unicode
    // pad keeps its pad and misses), comments and blank lines skipped
    // inside the random list too, and the 128-entry cap.
    //
    // Second-round seat 409: the bounds scan still tested every
    // character against all seven line-break spellings, and rescanned
    // each key line for its '='. A large config whose only breaks are
    // LF or CRLF now finds line ends and separators with indexOf; the
    // guard that proves that shape costs more than it saves on a
    // small config (measured), so small configs and any config with
    // a rarer break keep a scalar scan whose break test is one mask
    // dispatch instead of seven comparisons. Same rulings either way.
    static ClsSettings parse(String config) {
        boolean enabled = true;
        String root = "sample/default";
        int fps = 75;
        List<String> random = new ArrayList<>();
        boolean list = false;
        int length = config.length();
        boolean indexOfLines = length >= 4096 && onlyLfOrCrlfBreaks(config);
        int pos = 0;
        while (pos <= length) {
            int lineEnd;
            if (indexOfLines) {
                int newline = config.indexOf('\n', pos);
                lineEnd = newline < 0 ? length : newline;
            } else {
                lineEnd = pos;
                while (lineEnd < length && !isLineBreak(config.charAt(lineEnd))) {
                    lineEnd++;
                }
            }
            int start = stripStart(config, pos, lineEnd);
            int end = stripEnd(config, start, lineEnd);
            if (start < end && config.charAt(start) != '#') {
                if (list) {
                    if (end - start == 1 && config.charAt(start) == '>') {
                        list = false;
                    } else if (random.size() < 128) {
                        random.add(config.substring(start, end));
                    }
                } else if (isRandomConfigsOpen(config, start, end)) {
                    list = true;
                } else {
                    int separator;
                    if (indexOfLines) {
                        int equals = config.indexOf('=', start);
                        separator = equals >= 0 && equals < end ? equals : -1;
                    } else {
                        separator = -1;
                        for (int i = start; i < end; i++) {
                            if (config.charAt(i) == '=') {
                                separator = i;
                                break;
                            }
                        }
                    }
                    if (separator >= 0) {
                        int keyStart = stripStart(config, start, separator);
                        int keyEnd = stripEnd(config, keyStart, separator);
                        int valueStart = stripStart(config, separator + 1, end);
                        int valueEnd = stripEnd(config, valueStart, end);
                        if (regionEquals(config, keyStart, keyEnd, "B:use_custom")) {
                            enabled = useCustomValue(config, valueStart, valueEnd, enabled);
                        } else if (regionEquals(config, keyStart, keyEnd, "S:screen_config")) {
                            root = config.substring(valueStart, valueEnd);
                        } else if (regionEquals(config, keyStart, keyEnd, "I:fps_limit")) {
                            fps = fpsValue(config, valueStart, valueEnd, fps);
                        }
                    }
                }
            }
            if (lineEnd >= length) {
                break;
            }
            // \R reads \r\n as one break; the other spellings are one char.
            // A trailing break leaves one empty tail line, which the old
            // split dropped and the blank-line skip above ignores anyway.
            pos = lineEnd + 1;
            if (config.charAt(lineEnd) == '\r' && pos < length && config.charAt(pos) == '\n') {
                pos++;
            }
        }
        if (list) throw ClsExpression.invalid("unterminated random_configs");
        return new ClsSettings(enabled, root, List.copyOf(random), fps);
    }

    /**
     * Whether every line break in the config is LF or CRLF, so an
     * {@code indexOf('\n')} line end (with the CR stripped as
     * whitespace, as before) splits exactly where the scalar
     * {@code \R} scan would. Any rarer break spelling, or a CR not
     * followed by LF, keeps the scalar scan.
     */
    private static boolean onlyLfOrCrlfBreaks(String config) {
        if (config.indexOf('\u000b') >= 0 || config.indexOf('\f') >= 0
                || config.indexOf('\u0085') >= 0 || config.indexOf('\u2028') >= 0
                || config.indexOf('\u2029') >= 0) {
            return false;
        }
        int length = config.length();
        int cr = config.indexOf('\r');
        while (cr >= 0) {
            if (cr + 1 >= length || config.charAt(cr + 1) != '\n') {
                return false;
            }
            cr = config.indexOf('\r', cr + 1);
        }
        return true;
    }

    /** The {@code \R} line-break spellings: CR, LF, VT, FF, NEL, LS, PS. */
    private static boolean isLineBreak(char c) {
        // Bits 10-13 of the mask are LF, VT, FF, CR; the three
        // non-ASCII spellings are checked by name.
        return c < 64 ? ((0x3C00L >>> c) & 1L) != 0
                : c == '\u0085' || c == '\u2028' || c == '\u2029';
    }

    /**
     * The old {@code S:random_configs\s*<} full-line match, in place:
     * the literal, ASCII whitespace only, then {@code <} at the end.
     */
    private static boolean isRandomConfigsOpen(String text, int start, int end) {
        String literal = "S:random_configs";
        if (end - start < literal.length() + 1
                || !regionEquals(text, start, start + literal.length(), literal)) {
            return false;
        }
        int i = start + literal.length();
        while (i < end && isAsciiWhitespace(text.charAt(i))) {
            i++;
        }
        return i == end - 1 && text.charAt(i) == '<';
    }

    private static boolean regionEquals(String text, int start, int end, String literal) {
        if (end - start != literal.length()) {
            return false;
        }
        for (int i = 0; i < literal.length(); i++) {
            if (text.charAt(start + i) != literal.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Parses {@code I:fps_limit} clamped to 2..300. An ASCII integer literal
     * past {@code int} range (for example {@code 9999999999}) makes
     * {@code Integer.parseInt} throw, so it used to fall back to the default
     * 75 even though {@code 1000} clamps to 300; such a literal now clamps by
     * sign. Anything that is not an ASCII integer literal keeps the previous
     * value, as a malformed optional field did before. The ASCII check runs
     * before {@code parseInt}, which also accepts Unicode decimal digits
     * ({@code Character.digit}), so an Arabic-Indic or fullwidth spelling
     * used to install as the canonical limit instead of keeping the
     * previous value like other malformed spellings.
     */
    static int fpsValue(String value, int fallback) {
        return fpsValue(value, 0, value.length(), fallback);
    }

    private static int fpsValue(String text, int start, int end, int fallback) {
        int i = start;
        boolean negative = false;
        if (i < end && (text.charAt(i) == '+' || text.charAt(i) == '-')) {
            negative = text.charAt(i) == '-';
            i++;
        }
        if (i == end) return fallback;
        // The clamp makes any magnitude past 300 equivalent, so the
        // accumulation caps there instead of overflowing on a long
        // literal; every digit is still checked.
        int magnitude = 0;
        for (; i < end; i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') return fallback;
            if (magnitude <= 300) {
                magnitude = magnitude * 10 + (c - '0');
            }
        }
        return Math.clamp(negative ? -magnitude : magnitude, 2, 300);
    }

    /**
     * Parses {@code B:use_custom} with the tree's boolean grammar
     * ({@code 1}/{@code true} on, {@code 0}/{@code false} off, ASCII
     * case-insensitive; the splash package stays dependency-free, so the
     * grammar is mirrored here rather than imported). {@code
     * Boolean.parseBoolean} read {@code 1} and every unrecognised value as
     * off, so a typo silently disabled the custom splash; an unrecognised
     * value now keeps the previous setting, as a malformed
     * {@code I:fps_limit} already does.
     */
    static boolean useCustomValue(String value, boolean fallback) {
        return useCustomValue(value, 0, value.length(), fallback);
    }

    private static boolean useCustomValue(String text, int start, int end, boolean fallback) {
        if (end - start == 1 && text.charAt(start) == '1'
                || asciiEqualsIgnoreCase(text, start, end, "true")) return true;
        if (end - start == 1 && text.charAt(start) == '0'
                || asciiEqualsIgnoreCase(text, start, end, "false")) return false;
        return fallback;
    }

    private static boolean asciiEqualsIgnoreCase(String text, int start, int end, String canonical) {
        if (end - start != canonical.length()) return false;
        for (int i = 0; i < canonical.length(); i++) {
            char c = text.charAt(start + i);
            if (c >= 'A' && c <= 'Z') c = (char) (c + ('a' - 'A'));
            if (c != canonical.charAt(i)) return false;
        }
        return true;
    }

    /**
     * Strips ASCII whitespace only (space/tab/CR/LF/VT/FF), matching the
     * {@code \s} in the {@code random_configs} opener above. {@code String.strip}
     * also removes Unicode whitespace and the U+001C-U+001F separators, so an
     * em-space or separator-padded key or value was recognised as canonical
     * even though the same pad already misses in the opener seat.
     */
    static String asciiStrip(String text) {
        int start = stripStart(text, 0, text.length());
        int end = stripEnd(text, start, text.length());
        return start == 0 && end == text.length() ? text : text.substring(start, end);
    }

    private static int stripStart(String text, int start, int end) {
        while (start < end && isAsciiWhitespace(text.charAt(start))) {
            start++;
        }
        return start;
    }

    private static int stripEnd(String text, int start, int end) {
        while (end > start && isAsciiWhitespace(text.charAt(end - 1))) {
            end--;
        }
        return end;
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000b' || c == '\f' || c == '\r';
    }
}

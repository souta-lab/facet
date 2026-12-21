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
        this.values = values;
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
            String piece = continuing ? stripLeading(line) : line;
            if (!continuing) {
                String trimmed = piece.trim();
                if (trimmed.isEmpty() || trimmed.charAt(0) == '#' || trimmed.charAt(0) == '!') {
                    continue;
                }
            }
            if (endsWithOddBackslashes(piece)) {
                logical.append(piece, 0, piece.length() - 1);
                continuing = true;
                continue;
            }
            logical.append(piece);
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
        String s = logicalLine.trim();
        if (s.isEmpty()) {
            return;
        }
        int sep = -1;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') {
                // A backslash escapes the next character, so \= \: and "\ " stay in the key.
                i++;
                continue;
            }
            if (c == '=' || c == ':') {
                sep = i;
                break;
            }
            if (Character.isWhitespace(c)) {
                // "key value" spelling: whitespace is the separator.
                sep = i;
                break;
            }
        }
        final String key;
        final String value;
        if (sep < 0) {
            key = s;
            value = "";
        } else if (s.charAt(sep) == '=' || s.charAt(sep) == ':') {
            key = s.substring(0, sep).trim();
            value = s.substring(sep + 1).trim();
        } else {
            // whitespace separator: skip whitespace, plus an optional '=' or ':' separator
            // (standard .properties "key = value" / "key : value" form).
            key = s.substring(0, sep).trim();
            int j = sep;
            while (j < s.length() && Character.isWhitespace(s.charAt(j))) {
                j++;
            }
            if (j < s.length() && (s.charAt(j) == '=' || s.charAt(j) == ':')) {
                j++;
                while (j < s.length() && Character.isWhitespace(s.charAt(j))) {
                    j++;
                }
            }
            value = s.substring(j).trim();
        }
        if (key.isEmpty()) {
            return;
        }
        map.computeIfAbsent(unescape(key), k -> new ArrayList<>()).add(unescape(value));
    }

    private static String stripLeading(String s) {
        int i = 0;
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
            i++;
        }
        return s.substring(i);
    }

    private static boolean endsWithOddBackslashes(String s) {
        int n = 0;
        for (int i = s.length() - 1; i >= 0 && s.charAt(i) == '\\'; i--) {
            n++;
        }
        return (n & 1) == 1;
    }

    /** The grammar's escape spellings: \\, \n, \t, \:, \= and unicode. */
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
                case 'u' -> {
                    // Exactly four hex digits: Integer.parseInt would also
                    // accept a leading sign, decoding a garbled escape to a
                    // character the pack never wrote.
                    if (i + 4 < s.length() && isHex(s, i + 1, i + 5)) {
                        out.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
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
        if (v == null || v.isBlank()) {
            return List.of();
        }
        return List.of(v.trim().split("\\s+"));
    }

    public int getInt(String key, int fallback) {
        String v = get(key);
        if (v == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public boolean getBoolean(String key, boolean fallback) {
        String v = get(key);
        if (v == null) {
            return fallback;
        }
        return switch (v.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "true", "on", "yes" -> true;
            case "false", "off", "no" -> false;
            default -> fallback;
        };
    }

    public Map<String, List<String>> asMap() {
        return Collections.unmodifiableMap(values);
    }
}

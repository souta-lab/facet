package org.soutalab.facet.core.cem;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal, JDK-only JSON value model and recursive-descent parser for CEM {@code .jem}/{@code .jpm}
 * files. Object key insertion order is strictly preserved so animation property evaluation order
 * matches the JSON source order.
 */
public sealed interface CemJson
        permits CemJson.Obj, CemJson.Arr, CemJson.Str, CemJson.Num, CemJson.Bool, CemJson.Null {

    record Obj(Map<String, CemJson> entries) implements CemJson {
        public Obj {
            entries = Collections.unmodifiableMap(new LinkedHashMap<>(entries));
        }

        public CemJson get(String key) {
            return entries.get(key);
        }

        public boolean containsKey(String key) {
            return entries.containsKey(key);
        }
    }

    record Arr(List<CemJson> elements) implements CemJson {
        public Arr {
            elements = List.copyOf(elements);
        }

        public int size() {
            return elements.size();
        }

        public CemJson get(int index) {
            return elements.get(index);
        }
    }

    record Str(String value) implements CemJson {}

    record Num(double value) implements CemJson {
        public float floatValue() {
            return (float) value;
        }

        public int intValue() {
            return (int) value;
        }
    }

    record Bool(boolean value) implements CemJson {}

    enum Null implements CemJson {
        INSTANCE
    }

    static CemJson parse(String text) {
        if (text == null) {
            throw new CemParseException("JSON input is null");
        }
        if (text.length() > CemLimits.MAX_JSON_LENGTH) {
            throw new CemParseException("JSON input exceeds max length " + CemLimits.MAX_JSON_LENGTH);
        }
        Parser parser = new Parser(text);
        CemJson value = parser.parseValue(0);
        parser.skipWhitespace();
        if (parser.pos != parser.len) {
            throw new CemParseException("Unexpected trailing character at offset " + parser.pos);
        }
        return value;
    }

    static Obj parseObject(String text) {
        CemJson value = parse(text);
        if (value instanceof Obj obj) {
            return obj;
        }
        throw new CemParseException("Expected JSON object at root");
    }

    final class Parser {
        private final String src;
        private final int len;
        private int pos;

        Parser(String src) {
            this.src = src;
            this.len = src.length();
            if (this.len > 0 && src.charAt(0) == '\uFEFF') {
                this.pos = 1;
            }
        }

        void skipWhitespace() {
            while (pos < len) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        CemJson parseValue(int depth) {
            if (depth > CemLimits.MAX_JSON_DEPTH) {
                throw new CemParseException("JSON nesting exceeds max depth " + CemLimits.MAX_JSON_DEPTH);
            }
            skipWhitespace();
            if (pos >= len) {
                throw new CemParseException("Unexpected end of JSON input");
            }
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObjectValue(depth + 1);
                case '[' -> parseArrayValue(depth + 1);
                case '"' -> new Str(parseString());
                case 't' -> parseLiteral("true", new Bool(true));
                case 'f' -> parseLiteral("false", new Bool(false));
                case 'n' -> parseLiteral("null", Null.INSTANCE);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        yield parseNumber();
                    }
                    throw new CemParseException("Unexpected character '" + c + "' at offset " + pos);
                }
            };
        }

        private Obj parseObjectValue(int depth) {
            pos++; // '{'
            skipWhitespace();
            Map<String, CemJson> map = new LinkedHashMap<>();
            if (pos < len && src.charAt(pos) == '}') {
                pos++;
                return new Obj(map);
            }
            while (true) {
                skipWhitespace();
                if (pos >= len || src.charAt(pos) != '"') {
                    throw new CemParseException("Expected string key in object at offset " + pos);
                }
                String key = parseString();
                skipWhitespace();
                if (pos >= len || src.charAt(pos) != ':') {
                    throw new CemParseException("Expected ':' after key '" + key + "' at offset " + pos);
                }
                pos++;
                CemJson val = parseValue(depth);
                map.put(key, val);
                skipWhitespace();
                if (pos >= len) {
                    throw new CemParseException("Unterminated JSON object");
                }
                char next = src.charAt(pos++);
                if (next == '}') {
                    return new Obj(map);
                }
                if (next != ',') {
                    throw new CemParseException("Expected ',' or '}' in object at offset " + (pos - 1));
                }
            }
        }

        private Arr parseArrayValue(int depth) {
            pos++; // '['
            skipWhitespace();
            List<CemJson> list = new ArrayList<>();
            if (pos < len && src.charAt(pos) == ']') {
                pos++;
                return new Arr(list);
            }
            while (true) {
                list.add(parseValue(depth));
                skipWhitespace();
                if (pos >= len) {
                    throw new CemParseException("Unterminated JSON array");
                }
                char next = src.charAt(pos++);
                if (next == ']') {
                    return new Arr(list);
                }
                if (next != ',') {
                    throw new CemParseException("Expected ',' or ']' in array at offset " + (pos - 1));
                }
            }
        }

        private String parseString() {
            pos++; // '"'
            // Plain strings are the common case in .jem/.jpm files
            // (every key, most values): scan for the closing quote in
            // place and cut the value out with one substring, instead
            // of building a StringBuilder, appending char by char, and
            // copying again in toString. An escape, a raw control
            // character, or a missing closing quote falls through to
            // the original loop below untouched, so decoded values and
            // every refusal (message and offset) are exactly as before.
            int start = pos;
            for (int i = start; i < len; i++) {
                char c = src.charAt(i);
                if (c == '"') {
                    pos = i + 1;
                    return src.substring(start, i);
                }
                if (c == '\\' || c < 0x20) {
                    break;
                }
            }
            StringBuilder sb = new StringBuilder();
            while (pos < len) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c < 0x20) {
                    throw new CemParseException("Unescaped control character in string at offset " + (pos - 1));
                }
                if (c == '\\') {
                    if (pos >= len) {
                        throw new CemParseException("Unterminated escape sequence in string");
                    }
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > len) {
                                throw new CemParseException("Incomplete unicode escape at offset " + pos);
                            }
                            int code = 0;
                            for (int i = 0; i < 4; i++) {
                                int d = asciiHexDigit(src.charAt(pos + i));
                                if (d < 0) {
                                    throw new CemParseException("Invalid hex digit in unicode escape at offset " + (pos + i));
                                }
                                code = (code << 4) | d;
                            }
                            pos += 4;
                            sb.append((char) code);
                        }
                        default -> throw new CemParseException("Invalid escape '\\" + esc + "' at offset " + (pos - 1));
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new CemParseException("Unterminated JSON string");
        }

        private static int asciiHexDigit(char c) {
            if (c >= '0' && c <= '9') {
                return c - '0';
            }
            if (c >= 'a' && c <= 'f') {
                return c - 'a' + 10;
            }
            if (c >= 'A' && c <= 'F') {
                return c - 'A' + 10;
            }
            return -1;
        }

        private CemJson parseLiteral(String literal, CemJson value) {
            if (src.startsWith(literal, pos)) {
                pos += literal.length();
                return value;
            }
            throw new CemParseException("Invalid literal at offset " + pos);
        }

        private Num parseNumber() {
            int start = pos;
            if (src.charAt(pos) == '-') {
                pos++;
            }
            if (pos >= len) {
                throw new CemParseException("Incomplete number at offset " + start);
            }
            char first = src.charAt(pos);
            // Accumulate the integer magnitude in the grammar scan
            // (#1822): every number in a .jem/.jpm file was scanned
            // once to validate its spelling, copied out with
            // substring, then scanned again by Double.parseDouble.
            // A plain integer of at most 18 digits fits a long
            // exactly, and (double) of that long rounds exactly as
            // parseDouble rounds the same digits, so it returns
            // directly; a fraction, an exponent or a longer integer
            // keeps the substring + parseDouble path whole. The
            // accumulation wraps harmlessly past 18 digits because
            // that value is never read.
            long magnitude = 0;
            if (first == '0') {
                pos++;
            } else if (first >= '1' && first <= '9') {
                magnitude = first - '0';
                pos++;
                while (pos < len && isDigit(src.charAt(pos))) {
                    magnitude = magnitude * 10 + (src.charAt(pos) - '0');
                    pos++;
                }
            } else {
                throw new CemParseException("Invalid number at offset " + start);
            }
            int integerEnd = pos;
            if (pos < len && src.charAt(pos) == '.') {
                pos++;
                if (pos >= len || !isDigit(src.charAt(pos))) {
                    throw new CemParseException("Invalid fractional number at offset " + start);
                }
                while (pos < len && isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            if (pos < len && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
                pos++;
                if (pos < len && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) {
                    pos++;
                }
                if (pos >= len || !isDigit(src.charAt(pos))) {
                    throw new CemParseException("Invalid exponent in number at offset " + start);
                }
                while (pos < len && isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            if (integerEnd == pos
                    && integerEnd - start - (src.charAt(start) == '-' ? 1 : 0) <= 18) {
                double d = (double) magnitude;
                return new Num(src.charAt(start) == '-' ? -d : d);
            }
            String token = src.substring(start, pos);
            try {
                double d = Double.parseDouble(token);
                if (!Double.isFinite(d)) {
                    throw new CemParseException("Non-finite number: " + token);
                }
                return new Num(d);
            } catch (NumberFormatException e) {
                throw new CemParseException("Invalid number: " + token, e);
            }
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }
    }
}

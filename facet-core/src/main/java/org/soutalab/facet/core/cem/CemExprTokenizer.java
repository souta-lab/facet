package org.soutalab.facet.core.cem;

import java.util.ArrayList;
import java.util.List;

/**
 * Tokenizer for G5 CEM expressions.
 * <ul>
 *   <li>Identifiers: leading ASCII letter, followed by ASCII letters, digits, {@code _}, {@code :}, {@code .}.</li>
 *   <li>Numbers: leading ASCII digit, followed by ASCII digits and {@code .} (no exponent, no leading dot, no sign).</li>
 *   <li>Operators: {@code + - * / % ! && || >= <= == != > <}.</li>
 *   <li>Punctuation: {@code ( ) ,}.</li>
 *   <li>Whitespace: ASCII space, tab, CR and LF only, as in {@link CemJson}.</li>
 * </ul>
 */
final class CemExprTokenizer {

    enum Kind {
        IDENT,
        NUMBER,
        OPERATOR,
        LPAREN,
        RPAREN,
        COMMA,
        EOF
    }

    /**
     * {@code numberValue} carries a plain integer literal's value,
     * accumulated by the tokenizer scan (see below); it is
     * {@link Float#NaN} for every other token, including fraction and
     * longer-integer literals, whose value the parser still reads with
     * {@link Float#parseFloat}.
     */
    record Token(Kind kind, String text, int position, float numberValue) {
        Token(Kind kind, String text, int position) {
            this(kind, text, position, Float.NaN);
        }
    }

    private CemExprTokenizer() {}

    static List<Token> tokenize(String expr) {
        if (expr == null) {
            throw new CemParseException("Expression is null");
        }
        List<Token> tokens = new ArrayList<>();
        int len = expr.length();
        int i = 0;
        while (i < len) {
            char c = expr.charAt(i);
            if (isAsciiWhitespace(c)) {
                i++;
                continue;
            }
            if (isAsciiLetter(c)) {
                int start = i++;
                while (i < len && isIdentPart(expr.charAt(i))) {
                    i++;
                }
                add(tokens, new Token(Kind.IDENT, expr.substring(start, i), start));
                continue;
            }
            if (isAsciiDigit(c)) {
                int start = i++;
                int dots = 0;
                // Accumulate a plain integer's magnitude in this scan
                // instead of leaving the parser to rescan the substring
                // with Float.parseFloat. Nine digits fit an int exactly
                // and (float) of that int rounds exactly as parseFloat
                // rounds the same digits, so the carried value is the
                // parseFloat value bit for bit. Accumulation stops at
                // the first dot and past nine digits; a fraction or a
                // longer integer carries NaN and keeps the parser's
                // parseFloat path whole, including its non-finite
                // refusal for a huge literal.
                int magnitude = c - '0';
                while (i < len) {
                    char n = expr.charAt(i);
                    if (isAsciiDigit(n)) {
                        if (dots == 0 && i - start < 9) {
                            magnitude = magnitude * 10 + (n - '0');
                        }
                        i++;
                    } else if (n == '.') {
                        dots++;
                        i++;
                    } else {
                        break;
                    }
                }
                if (dots > 1) {
                    throw new CemParseException("Invalid numeric literal '" + expr.substring(start, i)
                            + "' at position " + start);
                }
                float numberValue = dots == 0 && i - start <= 9 ? (float) magnitude : Float.NaN;
                add(tokens, new Token(Kind.NUMBER, expr.substring(start, i), start, numberValue));
                continue;
            }
            if (c == '(') {
                add(tokens, new Token(Kind.LPAREN, "(", i++));
                continue;
            }
            if (c == ')') {
                add(tokens, new Token(Kind.RPAREN, ")", i++));
                continue;
            }
            if (c == ',') {
                add(tokens, new Token(Kind.COMMA, ",", i++));
                continue;
            }
            if (isOperatorStart(c)) {
                int start = i;
                // Match the two-character operators by char and reuse the
                // literal text, instead of cutting a two-character substring
                // out of the expression and equals-checking it for every
                // operator character (single operators included).
                if (i + 1 < len) {
                    char n = expr.charAt(i + 1);
                    String two = c == '&' && n == '&' ? "&&"
                            : c == '|' && n == '|' ? "||"
                            : c == '>' && n == '=' ? ">="
                            : c == '<' && n == '=' ? "<="
                            : c == '=' && n == '=' ? "=="
                            : c == '!' && n == '=' ? "!=" : null;
                    if (two != null) {
                        add(tokens, new Token(Kind.OPERATOR, two, start));
                        i += 2;
                        continue;
                    }
                }
                String one = switch (c) {
                    case '+' -> "+";
                    case '-' -> "-";
                    case '*' -> "*";
                    case '/' -> "/";
                    case '%' -> "%";
                    case '!' -> "!";
                    case '<' -> "<";
                    case '>' -> ">";
                    default -> null;
                };
                if (one == null) {
                    throw new CemParseException("Unsupported single operator '" + c + "' at position " + start);
                }
                add(tokens, new Token(Kind.OPERATOR, one, start));
                i++;
                continue;
            }
            throw new CemParseException("Unexpected character '" + c + "' in expression at position " + i);
        }
        tokens.add(new Token(Kind.EOF, "", len));
        return tokens;
    }

    private static void add(List<Token> tokens, Token token) {
        if (tokens.size() >= CemLimits.MAX_EXPR_TOKENS) {
            throw new CemParseException(
                    "Expression exceeds max token count " + CemLimits.MAX_EXPR_TOKENS);
        }
        tokens.add(token);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n';
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isIdentPart(char c) {
        return isAsciiLetter(c) || isAsciiDigit(c) || c == '_' || c == ':' || c == '.';
    }

    private static boolean isOperatorStart(char c) {
        return c == '+' || c == '-' || c == '*' || c == '/' || c == '%'
                || c == '!' || c == '&' || c == '|' || c == '<' || c == '>' || c == '=';
    }
}

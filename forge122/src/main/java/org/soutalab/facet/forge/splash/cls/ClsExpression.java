package org.soutalab.facet.forge.splash.cls;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class ClsExpression {
    private static final int MAX_DEPTH = 32;
    private static final int MAX_STEPS = 1024;
    private static final int MAX_STRING = 8192;

    interface Builtins {
        Object call(String name, List<Object> arguments);
    }

    record Function(List<String> parameters, ClsExpression body) {}

    private interface Operation {
        Object apply(Evaluation state, Map<String, Object> locals);
    }

    private record Node(int depth, Operation operation, Chain chain) {
        Object eval(Evaluation state, Map<String, Object> locals) {
            if (--state.steps < 0) throw invalid("expression step limit");
            return operation.apply(state, locals);
        }
    }

    /**
     * A flat left-associative chain of same-precedence binary operators
     * ({@code a + b - c + ...}). A chain is not nesting: its depth is the
     * deepest operand plus one, however many terms it has, and it evaluates
     * iteratively so the evaluation stack does not grow with the term count.
     * Total work stays bounded by the step budget, which every operand pays.
     */
    private static final class Chain {
        final int rank;
        final List<Node> operands = new ArrayList<>();
        final List<String> operators = new ArrayList<>();
        int maxOperandDepth;

        Chain(int rank, Node first) {
            this.rank = rank;
            operands.add(first);
            maxOperandDepth = first.depth;
        }
    }

    private static final class Evaluation {
        final Map<String, Object> variables;
        final Map<String, Map<Integer, Function>> functions;
        final Builtins builtins;
        int steps = MAX_STEPS;
        int calls;

        Evaluation(Map<String, Object> variables, Map<String, Map<Integer, Function>> functions, Builtins builtins) {
            this.variables = variables;
            this.functions = functions;
            this.builtins = builtins;
        }

        Object call(String name, List<Object> arguments) {
            Map<Integer, Function> overloads = functions.get(name);
            if (overloads == null) return builtins.call(name, arguments);
            Function function = overloads.get(arguments.size());
            if (function == null) throw invalid("wrong arity for " + name);
            if (++calls > MAX_DEPTH) throw invalid("function call depth limit");
            Map<String, Object> locals = new HashMap<>();
            for (int i = 0; i < arguments.size(); i++) locals.put(function.parameters.get(i), arguments.get(i));
            try {
                return function.body.root.eval(this, locals);
            } finally {
                calls--;
            }
        }
    }

    private final Node root;

    private ClsExpression(Node root) {
        this.root = root;
    }

    static ClsExpression compile(String source) {
        if (source.length() > MAX_STRING) throw invalid("expression length limit");
        Parser parser = new Parser(source);
        Node result = parser.expression(1, 1);
        if (!parser.end()) throw invalid("unexpected expression input");
        return new ClsExpression(result);
    }

    static ClsExpression literal(Object value) {
        return new ClsExpression(node(1, (state, locals) -> value));
    }

    Object evaluate(Map<String, Object> variables, Map<String, Map<Integer, Function>> functions, Builtins builtins) {
        return root.eval(new Evaluation(variables, functions, builtins), Map.of());
    }

    static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    static Number number(Object value) {
        if (value instanceof Number number && Double.isFinite(number.doubleValue())) return number;
        throw invalid("expected a finite number");
    }

    static boolean truth(Object value) {
        if (value instanceof Boolean flag) return flag;
        return number(value).doubleValue() != 0;
    }

    static String string(Object value) {
        if (value instanceof Double d && d == d.longValue()) return Long.toString(d.longValue());
        return value.toString();
    }

    /**
     * Whether {@code c} is ASCII whitespace (space/tab/CR/LF/VT/FF), the
     * only padding skipped between expression tokens.
     * {@code Character.isWhitespace} also skips Unicode whitespace and the
     * U+001C-U+001F separators, so an em-space or separator-padded
     * expression compiled as canonical instead of refusing.
     */
    static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000b' || c == '\f' || c == '\r';
    }

    private static Node node(int depth, Operation operation) {
        return node(depth, operation, null);
    }

    private static Node node(int depth, Operation operation, Chain chain) {
        if (depth > MAX_DEPTH) throw invalid("expression depth limit");
        return new Node(depth, operation, chain);
    }

    private static Node binaryNode(int rank, String operator, Node left, Node right) {
        Chain chain = left.chain;
        if (chain == null || chain.rank != rank) chain = new Chain(rank, left);
        chain.operators.add(operator);
        chain.operands.add(right);
        chain.maxOperandDepth = Math.max(chain.maxOperandDepth, right.depth);
        Chain flattened = chain;
        return node(chain.maxOperandDepth + 1, (state, locals) -> evaluateChain(flattened, state, locals), chain);
    }

    private static Object evaluateChain(Chain chain, Evaluation state, Map<String, Object> locals) {
        Object value = chain.operands.get(0).eval(state, locals);
        for (int i = 0; i < chain.operators.size(); i++) {
            String operator = chain.operators.get(i);
            // && and || each have their own precedence rank, so a chain holds
            // only one of them; stopping here skips exactly the operands that
            // left-associative short-circuit evaluation would skip.
            if (operator.equals("&&") && !truth(value)) return false;
            if (operator.equals("||") && truth(value)) return true;
            Object right = chain.operands.get(i + 1).eval(state, locals);
            value = switch (operator) {
                case "&&", "||" -> truth(right);
                default -> binary(operator, value, right);
            };
        }
        return value;
    }

    private static Object binary(String operator, Object left, Object right) {
        if (operator.equals("+") && (left instanceof String || right instanceof String)) {
            String a = string(left);
            String b = string(right);
            if (a.length() + b.length() > MAX_STRING) throw invalid("string length limit");
            return a + b;
        }
        if (operator.equals("==") || operator.equals("!=")) {
            boolean equal;
            if (left instanceof Long && right instanceof Long) equal = left.equals(right);
            else if (left instanceof Number a && right instanceof Number b) equal = a.doubleValue() == b.doubleValue();
            else equal = left.equals(right);
            return equal == operator.equals("==");
        }
        if (left instanceof Boolean || right instanceof Boolean) {
            return switch (operator) {
                case "&" -> truth(left) & truth(right);
                case "|" -> truth(left) | truth(right);
                case "^" -> truth(left) ^ truth(right);
                default -> throw invalid("unexpected Boolean operand");
            };
        }
        Number a = number(left);
        Number b = number(right);
        double x = a.doubleValue();
        double y = b.doubleValue();
        if ((operator.equals("/") || operator.equals("%")) && y == 0) throw invalid("division by zero");
        if (a instanceof Long && b instanceof Long) {
            long m = a.longValue();
            long n = b.longValue();
            return switch (operator) {
                case "+" -> m + n;
                case "-" -> m - n;
                case "*" -> m * n;
                case "/" -> m / n;
                case "%" -> m % n;
                case "&" -> m & n;
                case "|" -> m | n;
                case "^" -> m ^ n;
                case "<<" -> m << n;
                case ">>" -> m >> n;
                case ">>>" -> m >>> n;
                case "<" -> m < n;
                case ">" -> m > n;
                case "<=" -> m <= n;
                case ">=" -> m >= n;
                default -> throw invalid("unknown operator");
            };
        }
        return switch (operator) {
            case "+" -> number(x + y);
            case "-" -> number(x - y);
            case "*" -> number(x * y);
            case "/" -> number(x / y);
            case "%" -> number(x % y);
            case "&" -> a.longValue() & b.longValue();
            case "|" -> a.longValue() | b.longValue();
            case "^" -> a.longValue() ^ b.longValue();
            case "<" -> x < y;
            case ">" -> x > y;
            case "<=" -> x <= y;
            case ">=" -> x >= y;
            default -> throw invalid("expected integer operands");
        };
    }

    private static final class Parser {
        private static final List<List<String>> OPERATORS = List.of(
                List.of("||"), List.of("&&"), List.of("|"), List.of("^"), List.of("&"), List.of("==", "!="),
                List.of("<=", ">=", "<", ">"), List.of(">>>", ">>", "<<"), List.of("+", "-"), List.of("*", "/", "%"));
        // Longest first, so >>> wins over >> and <= over <. Built once:
        // operator() and prefix() run per token while compiling, and a
        // List.of there allocated a fresh list (and backing array) for
        // every operand and operator check.
        private static final List<String> OPERATOR_TOKENS = List.of(
                ">>>", "<<", ">>", "&&", "||", "==", "!=", "<=", ">=",
                "+", "-", "*", "/", "%", "<", ">", "&", "|", "^");
        private static final List<String> UNARY_TOKENS = List.of("-", "+", "!", "~");
        private final String source;
        private int cursor;

        Parser(String source) {
            this.source = source;
        }

        Node expression(int precedence, int depth) {
            if (depth > MAX_DEPTH) throw invalid("expression nesting limit");
            Node left = prefix(depth);
            while (true) {
                if (take(".")) {
                    String method = identifier();
                    if (!method.equals("min") && !method.equals("max")) throw invalid("unknown method " + method);
                    left = call(method, left, depth);
                    continue;
                }
                if (precedence == 1 && take("?")) {
                    Node condition = left;
                    Node yes = expression(1, depth + 1);
                    require(":");
                    Node no = expression(1, depth + 1);
                    left = node(1 + Math.max(condition.depth, Math.max(yes.depth, no.depth)),
                            (state, locals) -> (truth(condition.eval(state, locals)) ? yes : no).eval(state, locals));
                    continue;
                }
                String operator = operator();
                int rank = precedence(operator);
                if (rank < precedence) return left;
                cursor += operator.length();
                Node right = expression(rank + 1, depth + 1);
                left = binaryNode(rank, operator, left, right);
            }
        }

        private Node prefix(int depth) {
            if (take("(")) {
                Node result = expression(1, depth + 1);
                require(")");
                return result;
            }
            for (String unary : UNARY_TOKENS) {
                if (!take(unary)) continue;
                // Unary operators bind more tightly than all binary operators.
                Node operand = expression(12, depth + 1);
                return node(operand.depth + 1, (state, locals) -> {
                    Object value = operand.eval(state, locals);
                    return switch (unary) {
                        case "-" -> value instanceof Long n ? (Object) (-n) : -number(value).doubleValue();
                        case "+" -> number(value);
                        case "!" -> !truth(value);
                        default -> ~number(value).longValue();
                    };
                });
            }
            if (end()) throw invalid("missing operand");
            char first = source.charAt(cursor);
            if (first == '\'' || first == '"') return literal(readString(first)).root;
            if (isAsciiDigit(first) || first == '.') return literal(readNumber()).root;
            String name = identifier();
            if (name.equals("true") || name.equals("false")) return literal(Boolean.valueOf(name)).root;
            if (peek("(")) return call(name, null, depth);
            return node(1, (state, locals) -> {
                Object value = locals.get(name);
                if (value == null) value = state.variables.get(name);
                if (value == null) throw invalid("unknown variable " + name);
                return value;
            });
        }

        private Node call(String name, Node receiver, int depth) {
            require("(");
            List<Node> arguments = new ArrayList<>();
            if (receiver != null) arguments.add(receiver);
            if (!take(")")) {
                do {
                    if (arguments.size() == 32) throw invalid("too many function arguments");
                    arguments.add(expression(1, depth + 1));
                } while (take(","));
                require(")");
            }
            // Deepest argument decides the call depth (0 for no
            // arguments). A stream pipeline here allocated its
            // machinery for every call node compiled; the list is
            // at most 32 long, so walk it in place.
            int height = 0;
            for (Node argument : arguments) {
                if (argument.depth > height) height = argument.depth;
            }
            return node(height + 1, (state, locals) -> {
                List<Object> values = new ArrayList<>(arguments.size());
                for (Node argument : arguments) values.add(argument.eval(state, locals));
                return state.call(name, values);
            });
        }

        private String operator() {
            for (String op : OPERATOR_TOKENS) {
                if (peek(op)) return op;
            }
            return "";
        }

        private static int precedence(String operator) {
            for (int i = 0; i < OPERATORS.size(); i++) {
                if (OPERATORS.get(i).contains(operator)) return i + 2;
            }
            return 0;
        }

        private String identifier() {
            if (end() || !Character.isJavaIdentifierStart(source.charAt(cursor))) throw invalid("expected identifier");
            int start = cursor++;
            while (cursor < source.length() && Character.isJavaIdentifierPart(source.charAt(cursor))) cursor++;
            return source.substring(start, cursor);
        }

        private Number readNumber() {
            int start = cursor;
            if (source.startsWith("0x", cursor) || source.startsWith("0X", cursor)) {
                cursor += 2;
                // Accumulate the unsigned magnitude in the digit scan
                // itself: the bounds parse (and, with an underscore,
                // the substring copy plus strip) rescanned digits
                // this scan already walked, for every hex literal
                // compiled. A digit that would shift past 64 bits
                // marks overflow and the scan finishes, so the
                // refusal below names the whole literal exactly as
                // the parse did; the copy is paid only there.
                long value = 0;
                boolean overflow = false;
                boolean anyDigit = false;
                boolean underscore = false;
                while (cursor < source.length()) {
                    char c = source.charAt(cursor);
                    if (c == '_') {
                        underscore = true;
                        cursor++;
                        continue;
                    }
                    if (!isAsciiHexDigit(c)) break;
                    anyDigit = true;
                    int digit = c <= '9' ? c - '0' : (c | 32) - 'a' + 10;
                    if (!overflow) {
                        if ((value >>> 60) != 0) overflow = true;
                        else value = (value << 4) | digit;
                    }
                    cursor++;
                }
                if (!anyDigit) {
                    // Empty and underscore-only forms both stripped
                    // to the empty string the parse refused.
                    throw new NumberFormatException(
                            "For input string: \"\" under radix 16");
                }
                if (overflow) {
                    String digits = source.substring(start + 2, cursor);
                    if (underscore) digits = digits.replace("_", "");
                    throw new NumberFormatException("String value " + digits
                            + " exceeds range of unsigned long.");
                }
                return value;
            }
            // Accumulate a plain integer's magnitude in its digit
            // scan: the shape scan and the bounds parse (or, with an
            // underscore, the substring copy plus strip plus parse)
            // each rescanned digits this scan already walked, for
            // every number literal compiled. Growth stops at the
            // overflow bound and the scan finishes, so a garbled or
            // floating tail still rules the shape; a floating
            // literal discards the magnitude and keeps its string
            // for Double, paying the strip only when an underscore
            // is actually present.
            long magnitude = 0;
            boolean overflow = false;
            boolean underscore = false;
            boolean anyDigit = false;
            while (cursor < source.length()) {
                char c = source.charAt(cursor);
                if (c == '_') {
                    underscore = true;
                    cursor++;
                    continue;
                }
                if (!isAsciiDigit(c)) break;
                anyDigit = true;
                int digit = c - '0';
                if (!overflow) {
                    if (magnitude > (Long.MAX_VALUE - digit) / 10) overflow = true;
                    else magnitude = magnitude * 10 + digit;
                }
                cursor++;
            }
            boolean floating = false;
            if (cursor < source.length() && source.charAt(cursor) == '.'
                    && fractionDot(start)) {
                floating = true;
                cursor++;
                underscore |= digits();
            }
            if (cursor < source.length() && (source.charAt(cursor) == 'e' || source.charAt(cursor) == 'E')) {
                floating = true;
                cursor++;
                if (cursor < source.length() && (source.charAt(cursor) == '-' || source.charAt(cursor) == '+')) cursor++;
                underscore |= digits();
            }
            if (!floating) {
                if (!anyDigit) {
                    // A bare dot the fraction rule refused leaves an
                    // empty literal, which the bounds parse refused.
                    throw new NumberFormatException("For input string: \"\"");
                }
                if (overflow) {
                    String digits = source.substring(start, cursor);
                    if (underscore) digits = digits.replace("_", "");
                    throw new NumberFormatException(
                            "For input string: \"" + digits + "\"");
                }
                return magnitude;
            }
            String value = source.substring(start, cursor);
            if (underscore) value = value.replace("_", "");
            return number(Double.valueOf(value));
        }

        /**
         * Whether the {@code .} at the cursor is this literal's fraction
         * dot. A digit after it always is ({@code 5.5}, {@code .5}). An
         * integer part before it also makes a trailing dot one
         * ({@code 5.}, {@code 5.e2}, {@code 5. + 1}): the leading-dot
         * form already lands, and the CEM number grammar beside this
         * one accepts the trailing form, so refusing it dropped the
         * whole splash expression over a spelling every neighbouring
         * grammar reads. A dot before a name stays the method-call dot
         * ({@code 5.min(3)}, {@code 5. min(3)}), so only an exponent
         * marker or a non-name character after the dot (past any
         * padding) counts as trailing.
         */
        private boolean fractionDot(int start) {
            int next = cursor + 1;
            if (next < source.length() && isAsciiDigit(source.charAt(next))) {
                return true;
            }
            if (start >= cursor || !isAsciiDigit(source.charAt(start))) {
                // No integer part: the literal opened with this dot, so
                // a bare or doubled dot is not a number.
                return false;
            }
            if (next < source.length()
                    && (source.charAt(next) == 'e' || source.charAt(next) == 'E')) {
                return true;
            }
            while (next < source.length() && isAsciiWhitespace(source.charAt(next))) {
                next++;
            }
            return next >= source.length()
                    || !Character.isJavaIdentifierStart(source.charAt(next));
        }

        /** Consumes digits/underscores; reports whether an underscore was among them. */
        private boolean digits() {
            boolean underscore = false;
            while (cursor < source.length()
                    && (isAsciiDigit(source.charAt(cursor)) || source.charAt(cursor) == '_')) {
                if (source.charAt(cursor) == '_') underscore = true;
                cursor++;
            }
            return underscore;
        }

        // Numeric literals write ASCII digits only, like the ASCII
        // whitespace between tokens above. Character.isDigit and
        // Character.digit also accept Arabic-Indic, fullwidth and
        // other Unicode digits, and Long.parseLong/parseUnsignedLong
        // decode them through Character.digit, so a Unicode-digit
        // integer or hex literal compiled as the canonical value
        // instead of refusing like other non-grammar input. The
        // identifier grammar beside this stays Java's.
        private static boolean isAsciiDigit(char c) {
            return c >= '0' && c <= '9';
        }

        private static boolean isAsciiHexDigit(char c) {
            return isAsciiDigit(c) || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F';
        }

        private String readString(char quote) {
            cursor++;
            StringBuilder result = new StringBuilder();
            while (cursor < source.length()) {
                char ch = source.charAt(cursor++);
                if (ch == quote) return result.toString();
                if (ch == '\\' && cursor < source.length()) {
                    ch = switch (source.charAt(cursor++)) {
                        case 'n' -> '\n';
                        case 'r' -> '\r';
                        case 't' -> '\t';
                        default -> source.charAt(cursor - 1);
                    };
                }
                result.append(ch);
            }
            throw invalid("unterminated string");
        }

        private boolean end() {
            while (cursor < source.length() && isAsciiWhitespace(source.charAt(cursor))) cursor++;
            return cursor == source.length();
        }

        private boolean peek(String token) {
            return !end() && source.startsWith(token, cursor);
        }

        private boolean take(String token) {
            if (!peek(token)) return false;
            cursor += token.length();
            return true;
        }

        private void require(String token) {
            if (!take(token)) throw invalid("expected " + token);
        }
    }
}

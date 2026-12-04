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

    private record Node(int depth, Operation operation) {
        Object eval(Evaluation state, Map<String, Object> locals) {
            if (--state.steps < 0) throw invalid("expression step limit");
            return operation.apply(state, locals);
        }
    }

    private static final class Evaluation {
        final Map<String, Object> variables;
        final Map<String, Function> functions;
        final Builtins builtins;
        int steps = MAX_STEPS;
        int calls;

        Evaluation(Map<String, Object> variables, Map<String, Function> functions, Builtins builtins) {
            this.variables = variables;
            this.functions = functions;
            this.builtins = builtins;
        }

        Object call(String name, List<Object> arguments) {
            Function function = functions.get(name);
            if (function == null) return builtins.call(name, arguments);
            if (arguments.size() != function.parameters.size()) throw invalid("wrong arity for " + name);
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

    Object evaluate(Map<String, Object> variables, Map<String, Function> functions, Builtins builtins) {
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

    private static Node node(int depth, Operation operation) {
        if (depth > MAX_DEPTH) throw invalid("expression depth limit");
        return new Node(depth, operation);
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
                Node a = left;
                Node b = expression(rank + 1, depth + 1);
                left = node(1 + Math.max(a.depth, b.depth), (state, locals) -> {
                    Object value = a.eval(state, locals);
                    return switch (operator) {
                        case "&&" -> truth(value) && truth(b.eval(state, locals));
                        case "||" -> truth(value) || truth(b.eval(state, locals));
                        default -> binary(operator, value, b.eval(state, locals));
                    };
                });
            }
        }

        private Node prefix(int depth) {
            if (take("(")) {
                Node result = expression(1, depth + 1);
                require(")");
                return result;
            }
            for (String unary : List.of("-", "+", "!", "~")) {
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
            if (Character.isDigit(first) || first == '.') return literal(readNumber()).root;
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
            int height = arguments.stream().mapToInt(Node::depth).max().orElse(0);
            return node(height + 1, (state, locals) -> {
                List<Object> values = new ArrayList<>(arguments.size());
                for (Node argument : arguments) values.add(argument.eval(state, locals));
                return state.call(name, values);
            });
        }

        private String operator() {
            for (String op : List.of(">>>", "<<", ">>", "&&", "||", "==", "!=", "<=", ">=",
                    "+", "-", "*", "/", "%", "<", ">", "&", "|", "^")) {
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
                while (cursor < source.length()
                        && (Character.digit(source.charAt(cursor), 16) >= 0 || source.charAt(cursor) == '_')) cursor++;
                return Long.parseUnsignedLong(source.substring(start + 2, cursor).replace("_", ""), 16);
            }
            digits();
            if (cursor + 1 < source.length() && source.charAt(cursor) == '.'
                    && Character.isDigit(source.charAt(cursor + 1))) {
                cursor++;
                digits();
            }
            if (cursor < source.length() && (source.charAt(cursor) == 'e' || source.charAt(cursor) == 'E')) {
                cursor++;
                if (cursor < source.length() && (source.charAt(cursor) == '-' || source.charAt(cursor) == '+')) cursor++;
                digits();
            }
            String value = source.substring(start, cursor).replace("_", "");
            if (value.indexOf('.') >= 0 || value.indexOf('e') >= 0 || value.indexOf('E') >= 0) {
                return number(Double.valueOf(value));
            }
            return Long.valueOf(value);
        }

        private void digits() {
            while (cursor < source.length()
                    && (Character.isDigit(source.charAt(cursor)) || source.charAt(cursor) == '_')) cursor++;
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
            while (cursor < source.length() && Character.isWhitespace(source.charAt(cursor))) cursor++;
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

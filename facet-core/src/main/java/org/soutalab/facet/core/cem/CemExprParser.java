package org.soutalab.facet.core.cem;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Recursive-descent / precedence-climbing parser for G5 CEM expressions.
 * Enforces G5 precedence, left-associativity, load-time type checking, bounded AST nodes/depth,
 * literal integer {@code smooth} IDs, and bounded distinct {@code smooth} ID count.
 */
public final class CemExprParser {

    /** Resolves a model variable reference (e.g. {@code this.tx}, {@code head:hat.ry}) at load time. */
    @FunctionalInterface
    public interface VariableResolver {
        CemExpr.ModelVar resolve(String name);
    }

    private final List<CemExprTokenizer.Token> tokens;
    private final VariableResolver variableResolver;
    private final Set<Integer> smoothIds;
    private int pos;
    private int nodeCount;

    private CemExprParser(
            List<CemExprTokenizer.Token> tokens,
            VariableResolver variableResolver,
            Set<Integer> smoothIds) {
        this.tokens = tokens;
        this.variableResolver = variableResolver;
        this.smoothIds = smoothIds;
    }

    /** Parses an expression whose root MUST have type {@link CemExpr.Type#FLOAT}. */
    public static CemExpr parseFloat(String source, VariableResolver resolver) {
        return parseFloat(source, resolver, new HashSet<>());
    }

    /** Parses a float expression while sharing {@code smoothIds} across a whole {@code .jem}. */
    public static CemExpr parseFloat(String source, VariableResolver resolver, Set<Integer> smoothIds) {
        CemExpr expr = parseAny(source, resolver, smoothIds);
        if (expr.type() != CemExpr.Type.FLOAT) {
            throw new CemParseException("CEM expression must evaluate to FLOAT, got " + expr.type()
                    + ": " + source);
        }
        return expr;
    }

    /** Parses an expression whose root MUST have type {@link CemExpr.Type#BOOL}. */
    public static CemExpr parseBool(String source, VariableResolver resolver) {
        CemExpr expr = parseAny(source, resolver, new HashSet<>());
        if (expr.type() != CemExpr.Type.BOOL) {
            throw new CemParseException("Expected BOOL expression, got " + expr.type() + ": " + source);
        }
        return expr;
    }

    private static CemExpr parseAny(String source, VariableResolver resolver, Set<Integer> smoothIds) {
        List<CemExprTokenizer.Token> tokens = CemExprTokenizer.tokenize(source);
        CemExprParser parser = new CemExprParser(tokens, resolver, smoothIds);
        CemExpr expr = parser.parseBinary(1, 0);
        if (parser.peek().kind() != CemExprTokenizer.Kind.EOF) {
            throw new CemParseException("Unexpected token '" + parser.peek().text()
                    + "' at position " + parser.peek().position());
        }
        return expr;
    }

    private CemExprTokenizer.Token peek() {
        return tokens.get(pos);
    }

    private CemExprTokenizer.Token advance() {
        return tokens.get(pos++);
    }

    private <T extends CemExpr> T countNode(T node) {
        nodeCount++;
        if (nodeCount > CemLimits.MAX_EXPR_NODES) {
            throw new CemParseException("Expression exceeds max AST node count " + CemLimits.MAX_EXPR_NODES);
        }
        return node;
    }

    private void checkDepth(int depth) {
        if (depth > CemLimits.MAX_EXPR_DEPTH) {
            throw new CemParseException("Expression exceeds max nesting depth " + CemLimits.MAX_EXPR_DEPTH);
        }
    }

    private CemExpr parseBinary(int minPrec, int depth) {
        checkDepth(depth);
        CemExpr left = parseUnary(depth + 1);
        while (true) {
            CemExprTokenizer.Token tok = peek();
            if (tok.kind() != CemExprTokenizer.Kind.OPERATOR) {
                break;
            }
            int prec = binaryPrecedence(tok.text());
            if (prec < minPrec) {
                break;
            }
            advance();
            // prec + 1 gives left-associativity for equal-precedence operators.
            // A flat operator chain is not nesting, so the right operand keeps
            // this depth; parentheses, calls and unary operators still charge
            // depth, and the node budget bounds total parser recursion.
            CemExpr right = parseBinary(prec + 1, depth);
            left = makeBinary(tok.text(), left, right);
        }
        return left;
    }

    private CemExpr parseUnary(int depth) {
        checkDepth(depth);
        CemExprTokenizer.Token tok = peek();
        if (tok.kind() == CemExprTokenizer.Kind.OPERATOR) {
            switch (tok.text()) {
                case "+" -> {
                    advance();
                    CemExpr operand = parseUnary(depth + 1);
                    requireFloat(operand, "unary '+'");
                    return operand;
                }
                case "-" -> {
                    advance();
                    CemExpr operand = parseUnary(depth + 1);
                    requireFloat(operand, "unary '-'");
                    return countNode(new CemExpr.Neg(operand));
                }
                case "!" -> {
                    advance();
                    CemExpr operand = parseUnary(depth + 1);
                    requireBool(operand, "unary '!'");
                    return countNode(new CemExpr.Not(operand));
                }
                default -> throw new CemParseException(
                        "Unexpected unary operator '" + tok.text() + "' at position " + tok.position());
            }
        }
        return parsePrimary(depth + 1);
    }

    private CemExpr parsePrimary(int depth) {
        checkDepth(depth);
        CemExprTokenizer.Token tok = peek();
        return switch (tok.kind()) {
            case NUMBER -> {
                advance();
                // A plain integer of at most nine digits arrives with
                // its value already accumulated by the tokenizer scan;
                // it is always finite, so neither refusal below can
                // apply to it. Every other literal keeps the
                // parseFloat path and both refusals.
                float val = tok.numberValue();
                if (Float.isNaN(val)) {
                    try {
                        val = Float.parseFloat(tok.text());
                    } catch (NumberFormatException e) {
                        throw new CemParseException("Invalid float literal '" + tok.text() + "'", e);
                    }
                    if (!Float.isFinite(val)) {
                        throw new CemParseException("Non-finite float literal '" + tok.text() + "'");
                    }
                }
                yield countNode(new CemExpr.FloatConst(val));
            }
            case LPAREN -> {
                advance();
                CemExpr inner = parseBinary(1, depth + 1);
                if (peek().kind() != CemExprTokenizer.Kind.RPAREN) {
                    throw new CemParseException("Missing closing ')' at position " + peek().position());
                }
                advance();
                yield inner;
            }
            case IDENT -> {
                advance();
                if (peek().kind() == CemExprTokenizer.Kind.LPAREN) {
                    yield parseCall(tok.text(), depth + 1);
                }
                yield resolveIdentifier(tok.text(), tok.position());
            }
            default -> throw new CemParseException(
                    "Unexpected token '" + tok.text() + "' at position " + tok.position());
        };
    }

    private CemExpr parseCall(String name, int depth) {
        advance(); // '('
        List<CemExpr> args = new ArrayList<>();
        if (peek().kind() != CemExprTokenizer.Kind.RPAREN) {
            while (true) {
                args.add(parseBinary(1, depth + 1));
                if (peek().kind() == CemExprTokenizer.Kind.COMMA) {
                    advance();
                } else {
                    break;
                }
            }
        }
        if (peek().kind() != CemExprTokenizer.Kind.RPAREN) {
            throw new CemParseException("Expected ')' after arguments to '" + name
                    + "' at position " + peek().position());
        }
        advance();
        return buildFunction(name, args);
    }

    private CemExpr resolveIdentifier(String name, int position) {
        // Builtin names are recognised in any case, like the animation
        // variable seat (this.TX) and the axis-letter fields: SIN(1),
        // TRUE, PI or LIMB_SWING mean the builtin, not an unknown
        // variable that rejects the whole model. The model-variable
        // resolver below still receives the original spelling, so part
        // ids keep their exact case.
        String builtin = asciiLower(name);
        switch (builtin) {
            case "pi" -> { return countNode(new CemExpr.FloatConst((float) Math.PI)); }
            case "true" -> { return countNode(new CemExpr.BoolConst(true)); }
            case "false" -> { return countNode(new CemExpr.BoolConst(false)); }
            case "time" -> { return countNode(CemExpr.Time.INSTANCE); }
            default -> {}
        }
        CemRenderContext.FloatParam fp = CemRenderContext.FloatParam.parse(builtin);
        if (fp != null) {
            return countNode(new CemExpr.RenderFloat(fp));
        }
        CemRenderContext.BoolParam bp = CemRenderContext.BoolParam.parse(builtin);
        if (bp != null) {
            return countNode(new CemExpr.RenderBool(bp));
        }
        if (variableResolver != null) {
            CemExpr.ModelVar mv = variableResolver.resolve(name);
            if (mv != null) {
                return countNode(mv);
            }
        }
        throw new CemParseException("Unknown variable '" + name + "' at position " + position);
    }

    private CemExpr buildFunction(String name, List<CemExpr> args) {
        // Function names in any case, as in resolveIdentifier above;
        // error messages keep the spelling the pack wrote.
        return switch (asciiLower(name)) {
            case "random" -> {
                requireArity(name, args, 0, 1);
                if (args.isEmpty()) {
                    yield countNode(CemExpr.Random.INSTANCE);
                }
                requireFloat(args.get(0), name);
                yield countNode(new CemExpr.SeededRandom(args.get(0)));
            }
            case "sin" -> mathCall(CemExpr.MathFn.SIN, name, args, 1, 1);
            case "cos" -> mathCall(CemExpr.MathFn.COS, name, args, 1, 1);
            case "asin" -> mathCall(CemExpr.MathFn.ASIN, name, args, 1, 1);
            case "acos" -> mathCall(CemExpr.MathFn.ACOS, name, args, 1, 1);
            case "tan" -> mathCall(CemExpr.MathFn.TAN, name, args, 1, 1);
            case "atan" -> mathCall(CemExpr.MathFn.ATAN, name, args, 1, 1);
            case "atan2" -> mathCall(CemExpr.MathFn.ATAN2, name, args, 2, 2);
            case "torad" -> mathCall(CemExpr.MathFn.TORAD, name, args, 1, 1);
            case "todeg" -> mathCall(CemExpr.MathFn.TODEG, name, args, 1, 1);
            case "min" -> mathCall(CemExpr.MathFn.MIN, name, args, 2, Integer.MAX_VALUE);
            case "max" -> mathCall(CemExpr.MathFn.MAX, name, args, 2, Integer.MAX_VALUE);
            case "clamp" -> mathCall(CemExpr.MathFn.CLAMP, name, args, 3, 3);
            case "abs" -> mathCall(CemExpr.MathFn.ABS, name, args, 1, 1);
            case "floor" -> mathCall(CemExpr.MathFn.FLOOR, name, args, 1, 1);
            case "ceil" -> mathCall(CemExpr.MathFn.CEIL, name, args, 1, 1);
            case "exp" -> mathCall(CemExpr.MathFn.EXP, name, args, 1, 1);
            case "frac" -> mathCall(CemExpr.MathFn.FRAC, name, args, 1, 1);
            case "log" -> mathCall(CemExpr.MathFn.LOG, name, args, 1, 1);
            case "pow" -> mathCall(CemExpr.MathFn.POW, name, args, 2, 2);
            case "round" -> mathCall(CemExpr.MathFn.ROUND, name, args, 1, 1);
            case "signum" -> mathCall(CemExpr.MathFn.SIGNUM, name, args, 1, 1);
            case "sqrt" -> mathCall(CemExpr.MathFn.SQRT, name, args, 1, 1);
            case "fmod" -> mathCall(CemExpr.MathFn.FMOD, name, args, 2, 2);
            case "lerp" -> mathCall(CemExpr.MathFn.LERP, name, args, 3, 3);
            case "if" -> buildIf(args);
            case "between" -> {
                requireArity(name, args, 3, 3);
                for (CemExpr a : args) {
                    requireFloat(a, name);
                }
                yield countNode(new CemExpr.BetweenExpr(args.get(0), args.get(1), args.get(2)));
            }
            case "equals" -> {
                requireArity(name, args, 3, 3);
                for (CemExpr a : args) {
                    requireFloat(a, name);
                }
                yield countNode(new CemExpr.EqualsExpr(args.get(0), args.get(1), args.get(2)));
            }
            case "in" -> {
                requireArity(name, args, 2, Integer.MAX_VALUE);
                for (CemExpr a : args) {
                    requireFloat(a, name);
                }
                yield countNode(new CemExpr.InExpr(args.get(0), args.subList(1, args.size())));
            }
            case "smooth" -> buildSmooth(args);
            default -> throw new CemParseException("Unknown G5 function '" + name + "'");
        };
    }

    /**
     * Lower-cases an identifier for builtin recognition. The tokenizer
     * only ever produces ASCII identifiers (letters, digits, {@code _},
     * {@code :}, {@code .}), so this is exactly
     * the locale lower-case for every name that can reach
     * here, without the locale machinery — and an already-lowercase name
     * (the common pack spelling) is returned as-is instead of copied.
     */
    private static String asciiLower(String name) {
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                char[] chars = name.toCharArray();
                for (int j = i; j < chars.length; j++) {
                    char d = chars[j];
                    if (d >= 'A' && d <= 'Z') {
                        chars[j] = (char) (d + ('a' - 'A'));
                    }
                }
                return new String(chars);
            }
        }
        return name;
    }

    private CemExpr mathCall(CemExpr.MathFn fn, String name, List<CemExpr> args, int min, int max) {
        requireArity(name, args, min, max);
        for (CemExpr a : args) {
            requireFloat(a, name);
        }
        return countNode(new CemExpr.MathCall(fn, args));
    }

    private CemExpr buildIf(List<CemExpr> args) {
        if (args.size() < 3 || (args.size() & 1) == 0) {
            throw new CemParseException("if() requires an odd number of arguments >= 3, got " + args.size());
        }
        int last = args.size() - 1;
        for (int i = 0; i < last; i += 2) {
            requireBool(args.get(i), "if() condition");
            requireFloat(args.get(i + 1), "if() branch value");
        }
        requireFloat(args.get(last), "if() else value");
        return countNode(new CemExpr.IfExpr(args));
    }

    private CemExpr buildSmooth(List<CemExpr> args) {
        requireArity("smooth", args, 2, 4);
        for (CemExpr a : args) {
            requireFloat(a, "smooth");
        }
        int id = extractLiteralInt(args.get(0));
        smoothIds.add(id);
        if (smoothIds.size() > CemLimits.MAX_SMOOTH_ENTRIES) {
            throw new CemParseException(
                    "smooth() distinct ID count exceeds max " + CemLimits.MAX_SMOOTH_ENTRIES);
        }
        CemExpr up = args.size() >= 3 ? args.get(2) : null;
        CemExpr down = args.size() == 4 ? args.get(3) : null;
        return countNode(new CemExpr.SmoothExpr(id, args.get(1), up, down));
    }

    private static int extractLiteralInt(CemExpr expr) {
        float val;
        if (expr instanceof CemExpr.FloatConst fc) {
            val = fc.value();
        } else if (expr instanceof CemExpr.Neg neg && neg.operand() instanceof CemExpr.FloatConst fc) {
            val = -fc.value();
        } else {
            throw new CemParseException("smooth() ID must be a literal integer constant");
        }
        if (!Float.isFinite(val) || Math.rint(val) != val
                || val < Integer.MIN_VALUE || val > Integer.MAX_VALUE) {
            throw new CemParseException("smooth() ID must be a literal integer constant, got " + val);
        }
        return (int) val;
    }

    private CemExpr makeBinary(String op, CemExpr left, CemExpr right) {
        return switch (op) {
            case "+" -> binaryFloat(CemExpr.FloatOp.ADD, op, left, right);
            case "-" -> binaryFloat(CemExpr.FloatOp.SUB, op, left, right);
            case "*" -> binaryFloat(CemExpr.FloatOp.MUL, op, left, right);
            case "/" -> binaryFloat(CemExpr.FloatOp.DIV, op, left, right);
            case "%" -> binaryFloat(CemExpr.FloatOp.MOD, op, left, right);
            case "==" -> compare(CemExpr.CompareOp.EQ, op, left, right);
            case "!=" -> compare(CemExpr.CompareOp.NEQ, op, left, right);
            case ">" -> compare(CemExpr.CompareOp.GT, op, left, right);
            case ">=" -> compare(CemExpr.CompareOp.GTE, op, left, right);
            case "<" -> compare(CemExpr.CompareOp.LT, op, left, right);
            case "<=" -> compare(CemExpr.CompareOp.LTE, op, left, right);
            case "&&" -> logic(CemExpr.LogicOp.AND, op, left, right);
            case "||" -> logic(CemExpr.LogicOp.OR, op, left, right);
            default -> throw new CemParseException("Unsupported binary operator '" + op + "'");
        };
    }

    private CemExpr binaryFloat(CemExpr.FloatOp op, String sym, CemExpr left, CemExpr right) {
        requireFloat(left, sym);
        requireFloat(right, sym);
        return countNode(new CemExpr.BinaryFloat(op, left, right));
    }

    private CemExpr compare(CemExpr.CompareOp op, String sym, CemExpr left, CemExpr right) {
        requireFloat(left, sym);
        requireFloat(right, sym);
        return countNode(new CemExpr.Compare(op, left, right));
    }

    private CemExpr logic(CemExpr.LogicOp op, String sym, CemExpr left, CemExpr right) {
        requireBool(left, sym);
        requireBool(right, sym);
        return countNode(new CemExpr.Logic(op, left, right));
    }

    private static int binaryPrecedence(String op) {
        return switch (op) {
            case "||" -> 2;
            case "&&" -> 3;
            case "==", "!=" -> 7;
            case ">", ">=", "<", "<=" -> 8;
            case "+", "-" -> 10;
            case "*", "/", "%" -> 11;
            default -> -1;
        };
    }

    private static void requireArity(String name, List<CemExpr> args, int min, int max) {
        if (args.size() < min || args.size() > max) {
            throw new CemParseException("Function '" + name + "' expects "
                    + (min == max ? min : (min + ".." + max)) + " arguments, got " + args.size());
        }
    }

    private static void requireFloat(CemExpr expr, String context) {
        if (expr.type() != CemExpr.Type.FLOAT) {
            throw new CemParseException("Type mismatch in " + context + ": expected FLOAT, got " + expr.type());
        }
    }

    private static void requireBool(CemExpr expr, String context) {
        if (expr.type() != CemExpr.Type.BOOL) {
            throw new CemParseException("Type mismatch in " + context + ": expected BOOL, got " + expr.type());
        }
    }
}

package org.soutalab.facet.core.cem;

import java.util.List;

/**
 * Typed AST for G5 CEM animation expressions. All unknown identifiers, unknown functions,
 * arity mismatches, and type mismatches are rejected at parse time before any node is created.
 */
public sealed interface CemExpr permits
        CemExpr.FloatConst,
        CemExpr.BoolConst,
        CemExpr.Time,
        CemExpr.Random,
        CemExpr.RenderFloat,
        CemExpr.RenderBool,
        CemExpr.ModelVar,
        CemExpr.Neg,
        CemExpr.Not,
        CemExpr.BinaryFloat,
        CemExpr.Compare,
        CemExpr.Logic,
        CemExpr.MathCall,
        CemExpr.IfExpr,
        CemExpr.BetweenExpr,
        CemExpr.EqualsExpr,
        CemExpr.InExpr,
        CemExpr.SmoothExpr {

    enum Type {
        FLOAT,
        BOOL
    }

    Type type();

    default float evalFloat(CemState state, CemRenderContext ctx) {
        throw new IllegalStateException("Expected FLOAT expression, got " + type());
    }

    default boolean evalBool(CemState state, CemRenderContext ctx) {
        throw new IllegalStateException("Expected BOOL expression, got " + type());
    }

    record FloatConst(float value) implements CemExpr {
        @Override public Type type() { return Type.FLOAT; }
        @Override public float evalFloat(CemState state, CemRenderContext ctx) { return value; }
    }

    record BoolConst(boolean value) implements CemExpr {
        @Override public Type type() { return Type.BOOL; }
        @Override public boolean evalBool(CemState state, CemRenderContext ctx) { return value; }
    }

    enum Time implements CemExpr {
        INSTANCE;
        @Override public Type type() { return Type.FLOAT; }
        @Override public float evalFloat(CemState state, CemRenderContext ctx) { return ctx.dayTime(); }
    }

    enum Random implements CemExpr {
        INSTANCE;
        @Override public Type type() { return Type.FLOAT; }
        @Override public float evalFloat(CemState state, CemRenderContext ctx) { return ctx.nextRandom(); }
    }

    record RenderFloat(CemRenderContext.FloatParam param) implements CemExpr {
        @Override public Type type() { return Type.FLOAT; }
        @Override public float evalFloat(CemState state, CemRenderContext ctx) { return param.read(ctx); }
    }

    record RenderBool(CemRenderContext.BoolParam param) implements CemExpr {
        @Override public Type type() { return Type.BOOL; }
        @Override public boolean evalBool(CemState state, CemRenderContext ctx) { return param.read(ctx); }
    }

    record ModelVar(int partIndex, CemVariableType variable) implements CemExpr {
        @Override public Type type() { return Type.FLOAT; }
        @Override public float evalFloat(CemState state, CemRenderContext ctx) {
            return state.get(partIndex, variable);
        }
    }

    record Neg(CemExpr operand) implements CemExpr {
        @Override public Type type() { return Type.FLOAT; }
        @Override public float evalFloat(CemState state, CemRenderContext ctx) {
            return -operand.evalFloat(state, ctx);
        }
    }

    record Not(CemExpr operand) implements CemExpr {
        @Override public Type type() { return Type.BOOL; }
        @Override public boolean evalBool(CemState state, CemRenderContext ctx) {
            return !operand.evalBool(state, ctx);
        }
    }

    enum FloatOp {
        ADD, SUB, MUL, DIV, MOD
    }

    record BinaryFloat(FloatOp op, CemExpr left, CemExpr right) implements CemExpr {
        @Override public Type type() { return Type.FLOAT; }
        @Override public float evalFloat(CemState state, CemRenderContext ctx) {
            float l = left.evalFloat(state, ctx);
            float r = right.evalFloat(state, ctx);
            return switch (op) {
                case ADD -> l + r;
                case SUB -> l - r;
                case MUL -> l * r;
                case DIV -> l / r;
                case MOD -> l % r;
            };
        }
    }

    enum CompareOp {
        EQ, NEQ, GT, GTE, LT, LTE
    }

    record Compare(CompareOp op, CemExpr left, CemExpr right) implements CemExpr {
        @Override public Type type() { return Type.BOOL; }
        @Override public boolean evalBool(CemState state, CemRenderContext ctx) {
            float l = left.evalFloat(state, ctx);
            float r = right.evalFloat(state, ctx);
            return switch (op) {
                case EQ -> l == r;
                case NEQ -> l != r;
                case GT -> l > r;
                case GTE -> l >= r;
                case LT -> l < r;
                case LTE -> l <= r;
            };
        }
    }

    enum LogicOp {
        AND, OR
    }

    record Logic(LogicOp op, CemExpr left, CemExpr right) implements CemExpr {
        @Override public Type type() { return Type.BOOL; }
        @Override public boolean evalBool(CemState state, CemRenderContext ctx) {
            // Short-circuit evaluation per G5
            return switch (op) {
                case AND -> left.evalBool(state, ctx) && right.evalBool(state, ctx);
                case OR -> left.evalBool(state, ctx) || right.evalBool(state, ctx);
            };
        }
    }

    enum MathFn {
        SIN, COS, ASIN, ACOS, TAN, ATAN, ATAN2,
        TORAD, TODEG, MIN, MAX, CLAMP,
        ABS, FLOOR, CEIL, EXP, FRAC, LOG, POW,
        ROUND, SIGNUM, SQRT, FMOD, LERP
    }

    record MathCall(MathFn fn, List<CemExpr> args) implements CemExpr {
        public MathCall {
            args = List.copyOf(args);
        }

        @Override public Type type() { return Type.FLOAT; }

        @Override public float evalFloat(CemState state, CemRenderContext ctx) {
            // OptiFine CEM trig is degree-based: sin/cos/tan take degrees and
            // asin/acos/atan return degrees (torad/todeg convert explicitly).
            // atan2 stays in radians: its documented example atan2(1, 3) =
            // 0.3217505... is the radian value.
            return switch (fn) {
                case SIN -> (float) Math.sin(Math.toRadians(args.get(0).evalFloat(state, ctx)));
                case COS -> (float) Math.cos(Math.toRadians(args.get(0).evalFloat(state, ctx)));
                case ASIN -> (float) Math.toDegrees(Math.asin(args.get(0).evalFloat(state, ctx)));
                case ACOS -> (float) Math.toDegrees(Math.acos(args.get(0).evalFloat(state, ctx)));
                case TAN -> (float) Math.tan(Math.toRadians(args.get(0).evalFloat(state, ctx)));
                case ATAN -> (float) Math.toDegrees(Math.atan(args.get(0).evalFloat(state, ctx)));
                case ATAN2 -> {
                    float y = args.get(0).evalFloat(state, ctx);
                    float x = args.get(1).evalFloat(state, ctx);
                    yield (float) Math.atan2(y, x);
                }
                case TORAD -> (float) Math.toRadians(args.get(0).evalFloat(state, ctx));
                case TODEG -> (float) Math.toDegrees(args.get(0).evalFloat(state, ctx));
                case MIN -> {
                    float m = args.get(0).evalFloat(state, ctx);
                    for (int i = 1; i < args.size(); i++) {
                        m = Math.min(m, args.get(i).evalFloat(state, ctx));
                    }
                    yield m;
                }
                case MAX -> {
                    float m = args.get(0).evalFloat(state, ctx);
                    for (int i = 1; i < args.size(); i++) {
                        m = Math.max(m, args.get(i).evalFloat(state, ctx));
                    }
                    yield m;
                }
                case CLAMP -> {
                    float x = args.get(0).evalFloat(state, ctx);
                    float lo = args.get(1).evalFloat(state, ctx);
                    float hi = args.get(2).evalFloat(state, ctx);
                    yield x < lo ? lo : Math.min(x, hi);
                }
                case ABS -> Math.abs(args.get(0).evalFloat(state, ctx));
                case FLOOR -> (float) Math.floor(args.get(0).evalFloat(state, ctx));
                case CEIL -> (float) Math.ceil(args.get(0).evalFloat(state, ctx));
                case EXP -> (float) Math.exp(args.get(0).evalFloat(state, ctx));
                case FRAC -> {
                    // Sign-preserving fractional part: frac(-9.99992) is
                    // -0.99992 in OptiFine, so truncate toward zero rather
                    // than flooring (which would give ~0.00008).
                    float x = args.get(0).evalFloat(state, ctx);
                    yield x - (float) (x < 0 ? Math.ceil(x) : Math.floor(x));
                }
                case LOG -> (float) Math.log(args.get(0).evalFloat(state, ctx));
                case POW -> {
                    float a = args.get(0).evalFloat(state, ctx);
                    float b = args.get(1).evalFloat(state, ctx);
                    yield (float) Math.pow(a, b);
                }
                case ROUND -> (float) Math.round(args.get(0).evalFloat(state, ctx));
                case SIGNUM -> Math.signum(args.get(0).evalFloat(state, ctx));
                case SQRT -> (float) Math.sqrt(args.get(0).evalFloat(state, ctx));
                case FMOD -> {
                    float x = args.get(0).evalFloat(state, ctx);
                    float y = args.get(1).evalFloat(state, ctx);
                    yield x - y * (float) Math.floor(x / y);
                }
                case LERP -> {
                    // OptiFine argument order: lerp(k, x, y), factor first.
                    float k = args.get(0).evalFloat(state, ctx);
                    float x = args.get(1).evalFloat(state, ctx);
                    float y = args.get(2).evalFloat(state, ctx);
                    yield (1.0f - k) * x + k * y;
                }
            };
        }
    }

    /**
     * {@code if(cond1, val1, [cond2, val2, ...], elseVal)}. Evaluates conditions sequentially and
     * evaluates only the first matching branch (or {@code elseVal}).
     */
    record IfExpr(List<CemExpr> args) implements CemExpr {
        public IfExpr {
            args = List.copyOf(args);
        }

        @Override public Type type() { return Type.FLOAT; }

        @Override public float evalFloat(CemState state, CemRenderContext ctx) {
            int last = args.size() - 1;
            for (int i = 0; i < last; i += 2) {
                if (args.get(i).evalBool(state, ctx)) {
                    return args.get(i + 1).evalFloat(state, ctx);
                }
            }
            return args.get(last).evalFloat(state, ctx);
        }
    }

    record BetweenExpr(CemExpr value, CemExpr min, CemExpr max) implements CemExpr {
        @Override public Type type() { return Type.BOOL; }
        @Override public boolean evalBool(CemState state, CemRenderContext ctx) {
            float v = value.evalFloat(state, ctx);
            float lo = min.evalFloat(state, ctx);
            float hi = max.evalFloat(state, ctx);
            return v >= lo && v <= hi;
        }
    }

    record EqualsExpr(CemExpr a, CemExpr b, CemExpr epsilon) implements CemExpr {
        @Override public Type type() { return Type.BOOL; }
        @Override public boolean evalBool(CemState state, CemRenderContext ctx) {
            float x = a.evalFloat(state, ctx);
            float y = b.evalFloat(state, ctx);
            float eps = epsilon.evalFloat(state, ctx);
            return Math.abs(x - y) < eps;
        }
    }

    record InExpr(CemExpr target, List<CemExpr> candidates) implements CemExpr {
        public InExpr {
            candidates = List.copyOf(candidates);
        }

        @Override public Type type() { return Type.BOOL; }

        @Override public boolean evalBool(CemState state, CemRenderContext ctx) {
            float v = target.evalFloat(state, ctx);
            for (CemExpr c : candidates) {
                if (v == c.evalFloat(state, ctx)) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * {@code smooth(literalId, value[, upSec[, downSec]])}. ID is validated as a literal integer
     * at load time.
     */
    record SmoothExpr(int id, CemExpr valueExpr, CemExpr upSecExpr, CemExpr downSecExpr) implements CemExpr {
        @Override public Type type() { return Type.FLOAT; }

        @Override public float evalFloat(CemState state, CemRenderContext ctx) {
            float val = valueExpr.evalFloat(state, ctx);
            float up = upSecExpr != null ? upSecExpr.evalFloat(state, ctx) : 1.0f;
            float down = downSecExpr != null ? downSecExpr.evalFloat(state, ctx) : up;
            return state.smoother().smooth(id, val, up, down, ctx.nowSeconds());
        }
    }
}

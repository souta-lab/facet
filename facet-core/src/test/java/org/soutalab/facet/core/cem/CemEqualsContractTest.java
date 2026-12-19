package org.soutalab.facet.core.cem;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * OptiFine CEM documents {@code equals(x, y, margin)} as a strict
 * comparison, {@code |x - y| < margin} (OptiDocs, CEM Animation /
 * Functions). Evaluated through the production parser.
 */
class CemEqualsContractTest {

    private static boolean eval(String expr) {
        CemState state = new CemState(0, new float[0], new CemSmoother());
        return CemExprParser.parseBool(expr, null)
                .evalBool(state, CemRenderContext.defaults());
    }

    @Test
    void documentedExamplesAndInsideOutside() {
        // Examples from the OptiDocs function list.
        assertTrue(eval("equals(3, 6, 4)"));
        assertTrue(eval("equals(0.05, 10, 10)"));
        assertFalse(eval("equals(0.83, 0.06, 0.2)"));
        // Well inside / well outside the margin.
        assertTrue(eval("equals(1, 1, 0.1)"));
        assertTrue(eval("equals(0, 0.5, 1)"));
        assertFalse(eval("equals(1, 3, 1)"));
        assertFalse(eval("equals(1, 1, -1)"));
    }

    @Test
    void exactMarginIsNotEqual() {
        // Strict <: a difference exactly at the margin is outside it,
        // in either argument order, including a zero margin.
        assertFalse(eval("equals(1, 2, 1)"));
        assertFalse(eval("equals(2, 1, 1)"));
        assertFalse(eval("equals(0, 0, 0)"));
        assertFalse(eval("equals(5, 5, 0)"));
    }

    @Test
    void wrongArityAndBoolArgsFailClosed() {
        assertThrows(CemParseException.class,
                () -> CemExprParser.parseBool("equals(1, 2)", null));
        assertThrows(CemParseException.class,
                () -> CemExprParser.parseBool("equals(1, 2, 1, 1)", null));
        assertThrows(CemParseException.class,
                () -> CemExprParser.parseBool("equals(true, 1, 1)", null));
    }
}

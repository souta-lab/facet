package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * CTM values trim ASCII whitespace only: a control pad that survives
 * the properties layer as a unicode escape ({@code method=<FS>ctm})
 * is not padding, so the value does not land as canonical, like an
 * em-space pad already does not.
 */
class CtmRuleControlPaddedValuesContractTest {

    private static CtmRule parse(String text) {
        return CtmRule.parse(McPatcherProperties.parse(text), "x");
    }

    @Test
    void controlPaddedEnumAndBooleanValuesDoNotLand() {
        assertEquals(CtmRule.Method.UNKNOWN,
                parse("method=\\u001cctm\ntiles=0-1\n").method());
        assertEquals(CtmRule.Connect.UNKNOWN,
                parse("method=ctm\nconnect=\\u001dtile\ntiles=0-1\n").connect());
        assertFalse(parse("method=ctm\nlinked=\\u001ctrue\ntiles=0-1\n").linked());
        assertEquals(1,
                parse("method=random\nsymmetry=\\u001call\ntiles=0-1\n").symmetry());
        assertEquals(CtmRule.Method.UNKNOWN,
                parse("method=\u2003ctm\ntiles=0-1\n").method());
    }

    @Test
    void controlPaddedIntegerAndTokenValuesDoNotLand() {
        var weight = McPatcherProperties.parse(
                "method=ctm\nweight=\\u00015\ntiles=0-1\n");
        assertEquals(0, CtmRule.parse(weight, "x").weight());
        assertNotNull(CtmRule.garbledKnownKey(weight));
        var minHeight = McPatcherProperties.parse(
                "method=ctm\nminHeight=\\u001c3\ntiles=0-1\n");
        assertEquals(Integer.MIN_VALUE,
                CtmRule.parse(minHeight, "x").minHeight());
        assertTrue(CtmRule.legacyHeightBoundUnparseable(minHeight));
        assertTrue(CtmRule.randomLoopsInvalid(McPatcherProperties.parse(
                "method=random\nrandomLoops=\\u001c2\ntiles=0-1\n")));
        assertEquals(List.of("\u001ctop"),
                parse("method=ctm\nfaces=\\u001ctop\ntiles=0-1\n").faces());
        assertNull(parse("method=ctm\nheights=\\u001c0-16\ntiles=0-1\n")
                .heights());
        assertNotNull(CtmRule.weightsRefusal(McPatcherProperties.parse(
                "method=random\nweights=\\u001c5 1\ntiles=0-1\n")));
    }

    @Test
    void canonicalAsciiPaddingAndCaseFoldUnchanged() {
        var rule = parse("method=\t\u000Bctm\f\nconnect= tile \n"
                + "faces=top\nweight=\t5\nlinked= true\nsymmetry= all\n"
                + "minHeight=3\nheights=0-16\ntiles=0-1\n");
        assertEquals(CtmRule.Method.CTM, rule.method());
        assertEquals(CtmRule.Connect.TILE, rule.connect());
        assertEquals(List.of("top"), rule.faces());
        assertEquals(5, rule.weight());
        assertTrue(rule.linked());
        assertEquals(6, rule.symmetry());
        assertEquals(3, rule.minHeight());
        assertEquals(1, rule.heights().size());
        assertEquals(CtmRule.Method.CTM,
                parse("method=CTM\ntiles=0-1\n").method());
    }
}

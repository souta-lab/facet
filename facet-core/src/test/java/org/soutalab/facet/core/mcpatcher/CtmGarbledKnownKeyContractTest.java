package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;

import org.junit.jupiter.api.Test;

/**
 * A present-but-garbled known CTM key refuses the rule whole, named,
 * instead of silently applying with the default value: a garbled
 * {@code tintIndex=} read as untinted, {@code width=}/{@code height=} as 1,
 * {@code weight=} as 0, {@code innerSeams=}/{@code linked=} as false, and
 * an unknown {@code symmetry=} kept faces distinct. Absent keys keep
 * their defaults, mirroring {@code randomLoops=}/{@code heights=}.
 */
class CtmGarbledKnownKeyContractTest {

    private static final String PATH = "assets/minecraft/mcpatcher/ctm/rule.properties";

    private static McPatcherPackScanner.Result scan(String body) throws IOException {
        var pack = new HashMap<String, byte[]>();
        pack.put(PATH, body.getBytes(StandardCharsets.UTF_8));
        return McPatcherPackScanner.scan(PackResourceSource.ofMap(pack));
    }

    private static McPatcherPackScanner.Result scanRandom(String extra) throws IOException {
        return scan("method=random\ntiles=0-7\nmatchBlocks=stone\n" + extra + "\n");
    }

    private static ScannedCtmRule onlyRule(McPatcherPackScanner.Result result, String extra) {
        assertEquals(1, result.index().ctmRules().size(), extra);
        return result.index().ctmRules().get(0);
    }

    @Test
    void garbledValuesRefuseTheRuleWholeNamed() throws IOException {
        for (String bad : new String[] {
                "width=banana", "width=", "width=1.5", "width=2147483648",
                "height=banana", "height=",
                "tintIndex=banana", "tintIndex=",
                "weight=banana", "weight=",
                "innerSeams=banana", "innerSeams=", "innerSeams=1",
                "linked=banana", "linked=", "linked=0",
                "symmetry=banana", "symmetry=", "symmetry=opposites"}) {
            var result = scanRandom(bad);
            assertEquals(0, result.index().ctmRules().size(), bad);
            assertEquals(1, result.skipped().size(), bad);
            String refusal = result.refusals().get(PATH);
            assertTrue(refusal != null && refusal.contains(bad),
                    bad + " refusal names the key: " + refusal);
        }
    }

    @Test
    void garbledRepeatDimensionsRefuseInsteadOfDefaultingToOne() throws IOException {
        // width=banana used to read as 1, so this 1x2-shaped tile count
        // passed the repeat check and the rule applied at the wrong size.
        var result = scan("method=repeat\nwidth=banana\nheight=2\ntiles=0-1\nmatchBlocks=stone\n");
        assertEquals(0, result.index().ctmRules().size());
        assertTrue(result.refusals().get(PATH).contains("width=banana"));
        var heightResult = scan("method=repeat\nwidth=2\nheight=banana\ntiles=0-1\nmatchBlocks=stone\n");
        assertEquals(0, heightResult.index().ctmRules().size());
        assertTrue(heightResult.refusals().get(PATH).contains("height=banana"));
    }

    @Test
    void absentKeysKeepTheirDefaults() throws IOException {
        ScannedCtmRule rule = onlyRule(scanRandom(""), "absent");
        assertEquals(1, rule.repeatWidth());
        assertEquals(1, rule.repeatHeight());
        assertEquals(0, rule.rule().weight());
        assertFalse(rule.rule().innerSeams());
        assertFalse(rule.rule().linked());
        assertEquals(1, rule.rule().symmetry());
        assertTrue(rule.cutoutOverlay(), "absent tintIndex stays untinted");
    }

    @Test
    void validValuesStillApply() throws IOException {
        ScannedCtmRule repeat = onlyRule(scan(
                "method=repeat\nwidth=2\nheight=2\ntiles=0-3\nmatchBlocks=stone\n"), "repeat");
        assertEquals(2, repeat.repeatWidth());
        assertEquals(2, repeat.repeatHeight());

        ScannedCtmRule rule = onlyRule(scanRandom(
                "tintIndex=0\nweight=3\ninnerSeams=yes\nlinked=on\nsymmetry=opposite"), "valid");
        assertFalse(rule.cutoutOverlay(), "tintIndex=0 is a tinted rule, not untinted");
        assertEquals(3, rule.rule().weight());
        assertTrue(rule.rule().innerSeams());
        assertTrue(rule.rule().linked());
        assertEquals(2, rule.rule().symmetry());

        for (String spelling : new String[] {"true", "on", "yes", "TRUE"}) {
            assertTrue(onlyRule(scanRandom("innerSeams=" + spelling), spelling).rule().innerSeams(),
                    spelling);
            assertTrue(onlyRule(scanRandom("linked=" + spelling), spelling).rule().linked(),
                    spelling);
        }
        for (String spelling : new String[] {"false", "off", "no", "FALSE"}) {
            assertFalse(onlyRule(scanRandom("innerSeams=" + spelling), spelling).rule().innerSeams(),
                    spelling);
            assertFalse(onlyRule(scanRandom("linked=" + spelling), spelling).rule().linked(),
                    spelling);
        }
        assertEquals(1, onlyRule(scanRandom("symmetry=none"), "none").rule().symmetry());
        assertEquals(6, onlyRule(scanRandom("symmetry=all"), "all").rule().symmetry());
        assertEquals(2, onlyRule(scanRandom("symmetry=OPPOSITE"), "case").rule().symmetry());
    }
}

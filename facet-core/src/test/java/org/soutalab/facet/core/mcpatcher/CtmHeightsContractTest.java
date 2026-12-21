package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

/**
 * {@code heights=} is the modern height restriction: a list of single
 * heights and inclusive ranges. A rule carrying it used to be dropped
 * whole at scan; now it resolves only inside its heights, and an
 * unparseable value still drops the rule so the face falls back.
 */
class CtmHeightsContractTest {

    private static McPatcherPackScanner.Result scan(Map<String, String> files) throws IOException {
        var pack = new HashMap<String, byte[]>();
        files.forEach((name, text) -> pack.put("assets/minecraft/mcpatcher/ctm/" + name,
                text.getBytes(StandardCharsets.UTF_8)));
        return McPatcherPackScanner.scan(PackResourceSource.ofMap(pack));
    }

    private static Optional<CtmResolver.Resolved> resolveAt(CtmResolver resolver, int y) {
        return resolver.resolve(new CtmResolver.FaceQuery(
                null, "minecraft:stone", "north", null, y, 0, 0, y, 0, 2, 0L, 0, 0));
    }

    @Test
    void heightsRangesAndSinglesGateTheRule() throws IOException {
        var result = scan(Map.of("h.properties",
                "method=fixed\ntiles=high\nmatchBlocks=stone\nheights=0-16 32-48 64\n"));
        assertEquals(1, result.index().ctmRules().size(), "a heights= rule is scanned, not dropped");
        CtmResolver resolver = new CtmResolver(result.index());
        for (int y : new int[]{0, 16, 32, 48, 64}) {
            assertTrue(resolveAt(resolver, y).isPresent(), "y=" + y + " is inside heights=");
        }
        for (int y : new int[]{-1, 17, 31, 49, 63, 65}) {
            assertTrue(resolveAt(resolver, y).isEmpty(), "y=" + y + " is outside heights=");
        }
    }

    @Test
    void parenthesisedNegativeHeightsParse() throws IOException {
        CtmRule rule = CtmRule.parse(McPatcherProperties.parse(
                "method=fixed\ntiles=a\nheights=(-64)-(-1) 0-10\n"), "test");
        assertTrue(rule.heightMatches(-64));
        assertTrue(rule.heightMatches(-1));
        assertTrue(rule.heightMatches(10));
        assertFalse(rule.heightMatches(-65));
        assertFalse(rule.heightMatches(11));
    }

    @Test
    void heightsReplacesTheLegacyMinMaxPair() throws IOException {
        CtmRule rule = CtmRule.parse(McPatcherProperties.parse(
                "method=fixed\ntiles=a\nheights=100-110\nminHeight=0\nmaxHeight=10\n"), "test");
        assertTrue(rule.heightMatches(105));
        assertFalse(rule.heightMatches(5), "heights= present: minHeight/maxHeight do not also apply");

        CtmRule legacy = CtmRule.parse(McPatcherProperties.parse(
                "method=fixed\ntiles=a\nminHeight=0\nmaxHeight=10\n"), "test");
        assertTrue(legacy.heightMatches(5));
        assertFalse(legacy.heightMatches(105));
    }

    @Test
    void presentButBlankHeightsRefuseTheRuleAtScan() throws IOException {
        // heights= blank read as absent, so the rule installed widened to
        // the legacy pair / unbounded instead of refusing like faces=/biomes=.
        var result = scan(Map.of(
                "blank.properties", "method=fixed\ntiles=blank\nmatchBlocks=stone\nheights=\n",
                "legacy.properties", "method=fixed\ntiles=legacy\nmatchBlocks=stone\n"
                        + "heights= \nminHeight=0\nmaxHeight=10\n",
                "ok.properties", "method=fixed\ntiles=ok\nmatchBlocks=stone\nheights=0-255\n"));
        assertEquals(1, result.index().ctmRules().size(),
                "only the valid heights= rule installs: " + result.refusals());
        assertEquals("heights= has no height range",
                result.refusals().get("assets/minecraft/mcpatcher/ctm/blank.properties"));
        assertEquals("heights= has no height range",
                result.refusals().get("assets/minecraft/mcpatcher/ctm/legacy.properties"),
                "blank heights= must not fall back to the legacy pair it replaces");
        assertEquals("assets/minecraft/mcpatcher/ctm/ok.png",
                resolveAt(new CtmResolver(result.index()), 64).orElseThrow().tile().path());
    }

    @Test
    void unparseableHeightsDropTheRuleAtScan() throws IOException {
        var result = scan(Map.of(
                "bad.properties", "method=fixed\ntiles=bad\nmatchBlocks=stone\nheights=high-up\n",
                "ok.properties", "method=fixed\ntiles=ok\nmatchBlocks=stone\nheights=0-255\n"));
        assertEquals(1, result.index().ctmRules().size());
        assertTrue(result.skipped().contains("assets/minecraft/mcpatcher/ctm/bad.properties"));
        assertEquals("assets/minecraft/mcpatcher/ctm/ok.png",
                resolveAt(new CtmResolver(result.index()), 64).orElseThrow().tile().path());
    }
}

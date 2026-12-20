package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * A CTM rule key no Facet consumer reads (a typo like
 * {@code matchBlock=}, or a condition Facet has not implemented) used
 * to be silently ignored, so the rule applied wider than the pack
 * wrote it with no visible reason. It is now recorded in
 * {@code unsupported()} so the caller warns once per reload naming
 * the key(s); the rule still applies, because harmless extra keys in
 * real packs must not break them. CIT refuses unknown keys whole
 * instead, where the key is a matching condition.
 */
class CtmUnknownKeyWarnContractTest {

    private static McPatcherPackScanner.Result scan(Map<String, String> files) throws IOException {
        var pack = new HashMap<String, byte[]>();
        files.forEach((name, text) -> pack.put("assets/minecraft/mcpatcher/ctm/" + name,
                text.getBytes(StandardCharsets.UTF_8)));
        return McPatcherPackScanner.scan(PackResourceSource.ofMap(pack));
    }

    @Test
    void unknownKeysNamedSortedAndRuleStillApplies() throws IOException {
        var result = scan(Map.of("rule.properties",
                "method=fixed\ntiles=x\nmatchBlocks=stone\nmatchBlock=dirt\nbiome=plains\n"));
        assertEquals(1, result.index().ctmRules().size(), result.skipped().toString());
        assertTrue(result.refusals().isEmpty(), result.refusals().toString());
        assertEquals(1, result.unsupported().size(), result.unsupported().toString());
        String entry = result.unsupported().get(0);
        assertTrue(entry.contains("[biome, matchBlock]"), entry);
        assertTrue(entry.contains("rule.properties"), entry);
    }

    @Test
    void everyKnownKeyStaysSilent() throws IOException {
        var result = scan(Map.of("rule.properties",
                "method=repeat\ntiles=a b\nwidth=2\nheight=1\nconnect=block\n"
                        + "matchBlocks=stone\nmatchTiles=stone\nfaces=top\nbiomes=plains\n"
                        + "minHeight=0\nmaxHeight=255\nweights=1 1\ninnerSeams=true\n"
                        + "symmetry=opposite\nlinked=true\nweight=3\nrandomLoops=2\n"
                        + "metadata=0\ntintIndex=-1\nlayer=cutout\n"));
        assertEquals(1, result.index().ctmRules().size(), result.skipped().toString());
        assertTrue(result.unsupported().isEmpty(), result.unsupported().toString());
    }

    @Test
    void heightsAndTintBlockKeysStaySilent() throws IOException {
        var result = scan(Map.of("rule.properties",
                "method=fixed\ntiles=x\nmatchBlocks=stone\nheights=0-64\ntintBlock=grass\n"));
        assertEquals(1, result.index().ctmRules().size(), result.skipped().toString());
        assertTrue(result.unsupported().isEmpty(), result.unsupported().toString());
    }

    @Test
    void unknownKeyOnRefusedRuleNotDoubleReported() throws IOException {
        var result = scan(Map.of("rule.properties",
                "method=fixed\ntiles=x\nmatchBlocks=stone\nname=glass\nmatchBlock=dirt\n"));
        assertEquals(0, result.index().ctmRules().size());
        assertEquals(1, result.refusals().size(), result.refusals().toString());
        assertTrue(result.unsupported().isEmpty(), result.unsupported().toString());
    }
}

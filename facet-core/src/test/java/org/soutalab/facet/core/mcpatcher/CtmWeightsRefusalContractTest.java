package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;

import org.junit.jupiter.api.Test;

/**
 * CTM {@code weights=} validation: a garbled token silently became 1, a
 * negative one clamped to 0, and a present-but-empty value read as all
 * 1s, so {@code method=random} picks applied different shares than the
 * pack asked for. The Random Entities {@code weights.N} seat already
 * refuses its entry for these spellings; a CTM rule carrying one is now
 * refused whole (skipped, with a named refusal), while absent, explicit
 * zero, short and extra weight lists keep scanning unchanged.
 */
class CtmWeightsRefusalContractTest {

    private static final String PATH = "assets/minecraft/mcpatcher/ctm/rule.properties";

    private static McPatcherPackScanner.Result scan(String extra) throws IOException {
        var pack = new HashMap<String, byte[]>();
        pack.put(PATH, ("method=random\ntiles=0-3\nmatchBlocks=stone\n" + extra + "\n")
                .getBytes(StandardCharsets.UTF_8));
        return McPatcherPackScanner.scan(PackResourceSource.ofMap(pack));
    }

    @Test
    void garbledNegativeAndEmptyWeightsRefuseTheRule() throws IOException {
        for (String bad : new String[] {
                "weights=banana", "weights=1 banana 1", "weights=1.5",
                "weights=2147483648", "weights=-1", "weights=2 -5 1",
                "weights=", "weights=1 1 1 1 banana"}) {
            var result = scan(bad);
            assertEquals(0, result.index().ctmRules().size(), bad);
            assertEquals(1, result.skipped().size(), bad);
            String refusal = result.refusals().get(PATH);
            assertTrue(refusal != null && refusal.contains("weights="), bad);
        }
    }

    @Test
    void validWeightsKeepScanningUnchanged() throws IOException {
        var absent = scan("");
        assertEquals(1, absent.index().ctmRules().size());
        assertArrayEquals(new int[] {1, 1, 1, 1},
                absent.index().ctmRules().get(0).rule().weights());

        var explicit = scan("weights=0 2 3 4");
        assertEquals(1, explicit.index().ctmRules().size());
        assertArrayEquals(new int[] {0, 2, 3, 4},
                explicit.index().ctmRules().get(0).rule().weights());

        // Short lists pad with the defined average and extra weights are
        // ignored, exactly as TileRange.weights already expanded them.
        var shortList = scan("weights=2 4");
        assertEquals(1, shortList.index().ctmRules().size());
        assertArrayEquals(new int[] {2, 4, 3, 3},
                shortList.index().ctmRules().get(0).rule().weights());

        var extra = scan("weights=5 5 5 5 9");
        assertEquals(1, extra.index().ctmRules().size());
        assertArrayEquals(new int[] {5, 5, 5, 5},
                extra.index().ctmRules().get(0).rule().weights());
    }
}

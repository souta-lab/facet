package org.soutalab.facet.core.mcpatcher;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SkyLayer.ParseResult froze a desynced layer/reason pair: both set
 * (isValid() reads the layer alone, so the reason was silently
 * dropped), neither set (the scanner logged a null rejection reason),
 * or a blank reason naming nothing. parse() only ever builds the
 * valid/rejected shapes through its factories; the public record now
 * refuses the rest by name.
 */
class SkyLayerParseResultFrozenEntryContractTest {

    private static SkyLayer.ParseResult validParse() {
        return SkyLayer.parse(
                McPatcherProperties.parse(
                        "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\n"),
                "assets/minecraft/optifine/sky/world0/sky1.properties",
                SkyLayer.Profile.OPTIFINE_G5);
    }

    @Test
    void neitherLayerNorReasonRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> new SkyLayer.ParseResult(null, null, List.of()));
    }

    @Test
    void layerAndReasonTogetherRefused() {
        SkyLayer layer = validParse().layer();
        assertThrows(IllegalArgumentException.class,
                () -> new SkyLayer.ParseResult(layer, "rejected anyway", List.of()));
    }

    @Test
    void blankReasonRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> new SkyLayer.ParseResult(null, "", List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new SkyLayer.ParseResult(null, "  ", List.of()));
    }

    @Test
    void validAndRejectedShapesStillFreeze() {
        SkyLayer.ParseResult valid = validParse();
        assertTrue(valid.isValid());
        assertNull(valid.rejectionReason());

        SkyLayer.ParseResult rejected =
                new SkyLayer.ParseResult(null, "invalid blend 'bogus'", List.of("warned"));
        assertFalse(rejected.isValid());
        assertEquals("invalid blend 'bogus'", rejected.rejectionReason());
        assertEquals(List.of("warned"), rejected.warnings());
    }
}

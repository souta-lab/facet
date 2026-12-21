package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;

import org.junit.jupiter.api.Test;

/**
 * {@code faces=} / {@code biomes=} token validation: an unrecognised face
 * token silently never matched, an empty value read as unrestricted, and an
 * inverted {@code biomes=!garbage} list matched every biome. A rule carrying
 * any such token is refused whole (skipped, with a named refusal) instead of
 * rendering narrowed or widened; every valid spelling keeps scanning.
 */
class CtmFacesBiomesValidationContractTest {

    private static McPatcherPackScanner.Result scan(String extra) throws IOException {
        var pack = new HashMap<String, byte[]>();
        pack.put("assets/minecraft/mcpatcher/ctm/rule.properties",
                ("method=random\ntiles=0-7\nmatchBlocks=stone\n" + extra + "\n").getBytes(StandardCharsets.UTF_8));
        return McPatcherPackScanner.scan(PackResourceSource.ofMap(pack));
    }

    @Test
    void validFacesAndBiomesKeepScanning() throws IOException {
        for (String good : new String[] {
                "", "faces=top", "faces=sides north", "faces=ALL bottom up down east west south",
                "biomes=plains", "biomes=minecraft:desert ExtremeHills deep_ocean",
                "biomes=!plains !desert", "biomes=!plains desert",
                "faces=top\nbiomes=plains"}) {
            var result = scan(good);
            assertEquals(1, result.index().ctmRules().size(), good);
            assertEquals(0, result.skipped().size(), good);
        }
    }

    @Test
    void invalidFaceTokensRefuseTheRule() throws IOException {
        for (String bad : new String[] {"faces=banana", "faces=top banana", "faces=", "faces=top,"}) {
            var result = scan(bad);
            assertEquals(0, result.index().ctmRules().size(), bad);
            assertEquals(1, result.skipped().size(), bad);
            assertTrue(result.refusals().values().stream().anyMatch(r -> r.contains("faces=")), bad);
        }
    }

    @Test
    void invalidBiomeTokensRefuseTheRule() throws IOException {
        for (String bad : new String[] {
                "biomes=*", "biomes=!*", "biomes=!", "biomes=!!plains",
                "biomes=plains !desert", "biomes=plains,desert", "biomes="}) {
            var result = scan(bad);
            assertEquals(0, result.index().ctmRules().size(), bad);
            assertEquals(1, result.skipped().size(), bad);
            assertTrue(result.refusals().values().stream().anyMatch(r -> r.contains("biomes=")), bad);
        }
    }
}

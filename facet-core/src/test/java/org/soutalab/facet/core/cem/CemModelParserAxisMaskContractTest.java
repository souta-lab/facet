package org.soutalab.facet.core.cem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/**
 * Perf seat 386 (under #1822): {@code buildPart} validated
 * {@code invertAxis}/{@code mirrorTexture} with one walk, then rescanned
 * each value with up to six {@code indexOf} probes (lower and upper case
 * per letter) to derive the flip flags. The validation walk now returns
 * a letter mask gathered as it goes. Every subset, case spelling,
 * duplicate and separator spelling must flip exactly as the probes did,
 * an absent {@code mirrorTexture} still mirrors nothing, and garbled
 * values still refuse with the same field named.
 */
class CemModelParserAxisMaskContractTest {

    private static String jem(String invertAxis, String mirrorTexture) {
        String mirror = mirrorTexture == null
                ? "" : "\"mirrorTexture\": \"%s\",".formatted(mirrorTexture);
        return """
                {
                  "models": [
                    {
                      "part": "head",
                      "id": "inv",
                      "invertAxis": "%s",
                      %s
                      "translate": [2, 3, 4],
                      "boxes": [
                        { "coordinates": [1, 2, 3, 4, 5, 6], "textureOffset": [0, 0] }
                      ]
                    }
                  ]
                }
                """.formatted(invertAxis, mirror);
    }

    private static CemPart part(String invertAxis, String mirrorTexture) {
        return CemModelParser.parse("ok", jem(invertAxis, mirrorTexture))
                .models().get(0).customPart();
    }

    @Test
    void everyInvertSubsetFlipsExactlyItsAxes() {
        String[] spellings = {"", "x", "y", "xy", "z", "xz", "yz", "xyz"};
        for (int mask = 0; mask < spellings.length; mask++) {
            CemPart part = part(spellings[mask], "");
            assertEquals((mask & 1) != 0 ? -2.0f : 2.0f, part.translateX(), 1e-5f, spellings[mask]);
            assertEquals((mask & 2) != 0 ? -3.0f : 3.0f, part.translateY(), 1e-5f, spellings[mask]);
            assertEquals((mask & 4) != 0 ? -4.0f : 4.0f, part.translateZ(), 1e-5f, spellings[mask]);
        }
    }

    @Test
    void everyMirrorSubsetMirrorsExactlyItsAxes() {
        String[] spellings = {"", "u", "v", "uv"};
        for (int mask = 0; mask < spellings.length; mask++) {
            CemPart part = part("", spellings[mask]);
            assertEquals((mask & 1) != 0, part.mirrorU(), spellings[mask]);
            assertEquals((mask & 2) != 0, part.mirrorV(), spellings[mask]);
        }
        CemPart absent = part("x", null);
        assertEquals(false, absent.mirrorU());
        assertEquals(false, absent.mirrorV());
        assertEquals(-2.0f, absent.translateX(), 1e-5f);
    }

    @Test
    void caseDuplicatesAndSeparatorsKeepTheirMeaning() {
        CemPart upper = part("ZYX", "VU");
        assertEquals(-2.0f, upper.translateX(), 1e-5f);
        assertEquals(-3.0f, upper.translateY(), 1e-5f);
        assertEquals(-4.0f, upper.translateZ(), 1e-5f);
        assertEquals(true, upper.mirrorU());
        assertEquals(true, upper.mirrorV());

        CemPart mixed = part("xX, y;z/z_x-y", "u U,v;v/u_v-u");
        assertEquals(-2.0f, mixed.translateX(), 1e-5f);
        assertEquals(-3.0f, mixed.translateY(), 1e-5f);
        assertEquals(-4.0f, mixed.translateZ(), 1e-5f);
        assertEquals(true, mixed.mirrorU());
        assertEquals(true, mixed.mirrorV());

        CemPart separatorsOnly = part(" ,;/-_", " ,;/-_");
        assertEquals(2.0f, separatorsOnly.translateX(), 1e-5f);
        assertEquals(false, separatorsOnly.mirrorU());
        assertEquals(false, separatorsOnly.mirrorV());
    }

    @Test
    void garbledValuesStillRefuse() {
        assertThrows(CemParseException.class, () -> part("xray", ""));
        assertThrows(CemParseException.class, () -> part("", "true"));
        assertThrows(CemParseException.class, () -> part("x1", ""));
        assertThrows(CemParseException.class, () -> part("", "u2"));
    }
}

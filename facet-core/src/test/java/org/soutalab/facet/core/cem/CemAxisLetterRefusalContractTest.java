package org.soutalab.facet.core.cem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@code invertAxis}/{@code mirrorTexture} are letter sets read by
 * substring checks, so a word containing those letters used to flip
 * silently: {@code "xray"} inverted x+y and {@code "true"} mirrored U.
 * Letters outside the set now refuse the model; case, duplicates and
 * separators keep their existing meaning.
 */
class CemAxisLetterRefusalContractTest {

    private static String jem(String invertAxis, String mirrorTexture) {
        return """
                {
                  "models": [
                    {
                      "part": "head",
                      "id": "inv",
                      "invertAxis": "%s",
                      "mirrorTexture": "%s",
                      "translate": [2, 3, 4],
                      "boxes": [
                        { "coordinates": [1, 2, 3, 4, 5, 6], "textureOffset": [0, 0] }
                      ]
                    }
                  ]
                }
                """.formatted(invertAxis, mirrorTexture);
    }

    @Test
    void wordsContainingAxisLettersRefuseInsteadOfFlipping() {
        assertThrows(CemParseException.class, () -> CemModelParser.parse("bad", jem("xray", "")));
        assertThrows(CemParseException.class, () -> CemModelParser.parse("bad", jem("none", "")));
        assertThrows(CemParseException.class, () -> CemModelParser.parse("bad", jem("", "true")));
        assertThrows(CemParseException.class, () -> CemModelParser.parse("bad", jem("", "both")));
        assertThrows(CemParseException.class, () -> CemModelParser.parse("bad", jem("x1", "")));
    }

    @Test
    void letterSetsCaseDuplicatesAndSeparatorsUnchanged() {
        CemPart part = CemModelParser.parse("ok", jem("XY", "Uv")).models().get(0).customPart();
        assertEquals(-2.0f, part.translateX(), 1e-5f);
        assertEquals(-3.0f, part.translateY(), 1e-5f);
        assertEquals(4.0f, part.translateZ(), 1e-5f);
        assertTrue(part.mirrorU());
        assertTrue(part.mirrorV());

        CemPart plain = CemModelParser.parse("ok", jem("", "")).models().get(0).customPart();
        assertEquals(2.0f, plain.translateX(), 1e-5f);
        assertFalse(plain.mirrorU());
        assertFalse(plain.mirrorV());

        CemPart separated = CemModelParser.parse("ok", jem("x, z", "u-v")).models().get(0).customPart();
        assertEquals(-2.0f, separated.translateX(), 1e-5f);
        assertEquals(3.0f, separated.translateY(), 1e-5f);
        assertEquals(-4.0f, separated.translateZ(), 1e-5f);
        assertTrue(separated.mirrorU());
        assertTrue(separated.mirrorV());
    }
}

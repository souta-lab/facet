package org.soutalab.facet.core.cem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Every optional field in {@code CemModelParser} reads an explicit JSON null as absent
 * (boxes/sprites/animations/submodel, the {@code optional*} helpers, a null canonical
 * face key falling back to its alias). The box mode switch was the exception: it tested
 * key presence, so {@code "textureOffset": null} switched the box out of per-face UV
 * mode, int-cast its dimensions, and discarded its {@code uv*} faces.
 */
class CemTextureOffsetNullContractTest {

    private static CemBox box(String boxFields) {
        String jem = """
                {
                  "models": [
                    {
                      "part": "head",
                      "id": "h",
                      "boxes": [
                        { "coordinates": [0, 0, 0, 2.5, 2, 2], %s }
                      ]
                    }
                  ]
                }
                """.formatted(boxFields);
        return CemModelParser.parse("test", jem).models().get(0).customPart().boxes().get(0);
    }

    @Test
    void nullTextureOffsetKeepsPerFaceUvModeAndFloatDimensions() {
        CemBox box = box("\"textureOffset\": null, \"uvNorth\": [1, 2, 3, 4]");
        assertTrue(box.perFaceUv(), "null textureOffset is absent, so face-UV mode stays");
        assertEquals(2.5f, box.width(), "dimensions stay float outside textureOffset mode");
        assertNotNull(box.faceUvs());
        assertEquals(new CemBox.FaceUv(1, 2, 3, 4), box.faceUvs().north());
    }

    @Test
    void nullTextureOffsetWithoutFacesMatchesAbsent() {
        CemBox box = box("\"textureOffset\": null");
        assertTrue(box.perFaceUv());
        assertEquals(2.5f, box.width());
        assertNotNull(box.faceUvs());
        assertNull(box.faceUvs().north());
    }

    @Test
    void realTextureOffsetStillSelectsTextureOffsetMode() {
        CemBox box = box("\"textureOffset\": [4, 5], \"uvNorth\": [1, 2, 3, 4]");
        assertFalse(box.perFaceUv());
        assertEquals(4, box.textureOffsetU());
        assertEquals(5, box.textureOffsetV());
        assertEquals(2.0f, box.width(), "G5 int-casts dimensions in textureOffset mode");
        assertNull(box.faceUvs());
    }

    @Test
    void absentTextureOffsetStillSelectsPerFaceUvMode() {
        CemBox box = box("\"uvNorth\": [1, 2, 3, 4]");
        assertTrue(box.perFaceUv());
        assertEquals(2.5f, box.width());
        assertEquals(new CemBox.FaceUv(1, 2, 3, 4), box.faceUvs().north());
    }

    @Test
    void malformedTextureOffsetIsStillRefused() {
        assertThrows(CemParseException.class, () -> box("\"textureOffset\": \"x\""));
        assertThrows(CemParseException.class, () -> box("\"textureOffset\": [1]"));
        assertThrows(CemParseException.class, () -> box("\"textureOffset\": [1, \"a\"]"));
    }
}

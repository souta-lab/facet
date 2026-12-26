package org.soutalab.facet.core.cem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Additive custom geometry (issue #2767, Souta's option-1 ruling): boxes and
 * sprites on {@code attach=true} parts draw with the root sheet; an
 * {@code attach=false} entry is never drawn additively and a part whose
 * effective sheet differs from the root is never drawn with the root sheet.
 * Both stay named in {@code unsupportedFeatures()} until phase 2, and the
 * diagnostic and the draw share the one {@code drawsAdditiveGeometry} ruling.
 */
class CemAdditiveGeometryContractTest {

    private static final String BOX =
            "\"boxes\": [ { \"coordinates\": [0, 0, 0, 2, 2, 2], \"textureOffset\": [0, 0] } ]";

    @Test
    void attachTrueGeometryOnTheRootSheetDrawsAndIsNotReported() {
        String jem = """
                { "texture": "root_sheet",
                  "models": [ { "part": "head", "id": "hat", "attach": true, %s,
                      "sprites": [ { "coordinates": [0, -2, 0, 4, 4, 1],
                                     "textureOffset": [8, 0] } ],
                      "submodels": [ { "id": "tip", %s } ] } ] }
                """.formatted(BOX, BOX);
        CemProgram program = CemModelParser.parse("kind", jem);
        CemModelEntry entry = program.models().get(0);
        assertTrue(program.drawsAdditiveGeometry(entry, entry.customPart()));
        assertTrue(program.drawsAdditiveGeometry(entry, entry.customPart().submodels().get(0)),
                "a submodel inheriting the root sheet draws with it");
        assertTrue(program.hasAdditiveGeometry());
        assertEquals(List.of(), program.unsupportedFeatures(),
                "drawn geometry is not reported never-drawn");
    }

    @Test
    void attachTrueGeometryWithNoSheetAnywhereDrawsOnTheVanillaSheet() {
        String jem = """
                { "models": [ { "part": "head", "id": "hat", "attach": true, %s } ] }
                """.formatted(BOX);
        CemProgram program = CemModelParser.parse("kind", jem);
        assertTrue(program.hasAdditiveGeometry(),
                "no root texture means the vanilla entity sheet is the root sheet");
        assertEquals(List.of(), program.unsupportedFeatures());
    }

    @Test
    void attachFalseGeometryIsNeverDrawnAdditivelyAndStaysNamed() {
        String jem = """
                { "models": [ { "part": "head", "id": "hat", "attach": false, %s,
                      "submodels": [ { "id": "tip", %s } ] } ] }
                """.formatted(BOX, BOX);
        CemProgram program = CemModelParser.parse("kind", jem);
        CemModelEntry entry = program.models().get(0);
        assertFalse(program.drawsAdditiveGeometry(entry, entry.customPart()));
        assertFalse(program.drawsAdditiveGeometry(entry, entry.customPart().submodels().get(0)),
                "replacement semantics cover the whole tree until phase 2");
        assertFalse(program.hasAdditiveGeometry());
        List<String> reasons = program.unsupportedFeatures();
        assertEquals(1, reasons.size());
        assertTrue(reasons.get(0).startsWith("custom geometry is never drawn"), reasons.get(0));
        assertTrue(reasons.get(0).contains("hat") && reasons.get(0).contains("tip"),
                reasons.get(0));
    }

    @Test
    void ownTexturePartIsNotDrawnWithTheRootSheetAndStaysNamed() {
        String jem = """
                { "texture": "root_sheet",
                  "models": [ { "part": "head", "id": "hat", "attach": true,
                      "texture": "hat_sheet", %s,
                      "submodels": [ { "id": "tip", %s },
                                     { "id": "brim", "texture": "root_sheet", %s } ] } ] }
                """.formatted(BOX, BOX, BOX);
        CemProgram program = CemModelParser.parse("kind", jem);
        CemModelEntry entry = program.models().get(0);
        CemPart hat = entry.customPart();
        assertFalse(program.drawsAdditiveGeometry(entry, hat),
                "a part declaring its own texture is not drawn with the root sheet");
        assertFalse(program.drawsAdditiveGeometry(entry, hat.submodels().get(0)),
                "a submodel inheriting the part sheet is not drawn either");
        assertTrue(program.drawsAdditiveGeometry(entry, hat.submodels().get(1)),
                "a submodel declaring the root sheet itself draws with it");
        assertTrue(program.hasAdditiveGeometry(), "the brim still draws");
        List<String> reasons = program.unsupportedFeatures();
        assertEquals(2, reasons.size(), reasons.toString());
        assertTrue(reasons.get(0).startsWith("custom geometry is never drawn"), reasons.get(0));
        assertTrue(reasons.get(0).contains("hat") && reasons.get(0).contains("tip")
                && !reasons.get(0).contains("brim"), reasons.get(0));
        assertTrue(reasons.get(1).startsWith("per-part texture is never bound"), reasons.get(1));
    }

    @Test
    void partDeclaringTheRootSheetByAnotherSpellingDraws() {
        String jem = """
                { "texture": "root_sheet",
                  "models": [ { "part": "head", "id": "hat", "attach": true,
                      "texture": "./root_sheet.png", %s } ] }
                """.formatted(BOX);
        CemProgram program = CemModelParser.parse("kind", jem);
        assertTrue(program.hasAdditiveGeometry(),
                "the resolved sheet is compared, not the authored spelling");
        assertEquals(List.of(), program.unsupportedFeatures());
    }

    @Test
    void animationOnlyAndGeometryFreeProgramsHaveNoAdditiveGeometry() {
        String jem = """
                { "models": [ { "part": "head", "id": "h", "attach": true,
                      "animations": [ { "this.ry": "head_yaw" } ] } ] }
                """;
        CemProgram program = CemModelParser.parse("kind", jem);
        assertFalse(program.hasAdditiveGeometry());
        assertEquals(List.of(), program.unsupportedFeatures());
    }
}

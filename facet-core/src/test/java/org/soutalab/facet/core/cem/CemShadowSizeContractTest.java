package org.soutalab.facet.core.cem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Root CEM {@code shadowSize} (round 23 F51 record-half, consumer in issue #2774):
 * the key is recorded on the program, in-era-range values are consumed by the
 * shadow seat and no longer named unsupported, and values outside the era range
 * 0..1 stay named unsupported with the range reason instead of being applied.
 */
class CemShadowSizeContractTest {

    @Test
    void declaredShadowSizeIsRecordedAndNamedUnsupported() {
        String jem = """
                { "shadowSize": 2.5,
                  "models": [ { "part": "head", "id": "h" } ] }
                """;
        CemProgram program = CemModelParser.parse("wolf", jem);
        assertEquals(2.5f, program.shadowSize());
        assertEquals(List.of("shadowSize outside era range 0..1 is never applied (2.5)"),
                program.unsupportedFeatures());
    }

    @Test
    void absentOrUnitShadowSizeIsNotReported() {
        CemProgram absent = CemModelParser.parse("wolf",
                "{ \"models\": [ { \"part\": \"head\", \"id\": \"h\" } ] }");
        assertEquals(1.0f, absent.shadowSize());
        assertEquals(List.of(), absent.unsupportedFeatures());

        CemProgram unit = CemModelParser.parse("wolf",
                "{ \"shadowSize\": 1, \"models\": [ { \"part\": \"head\", \"id\": \"h\" } ] }");
        assertEquals(1.0f, unit.shadowSize());
        assertEquals(List.of(), unit.unsupportedFeatures());
    }

    @Test
    void zeroShadowSizeIsRecordedAndConsumed() {
        CemProgram program = CemModelParser.parse("wolf",
                "{ \"shadowSize\": 0, \"models\": [ { \"part\": \"head\", \"id\": \"h\" } ] }");
        assertEquals(0.0f, program.shadowSize());
        assertEquals(List.of(), program.unsupportedFeatures());
    }

    @Test
    void shadowSizeWithoutModelsIsStillRecorded() {
        CemProgram program = CemModelParser.parse("wolf", "{ \"shadowSize\": 0.5 }");
        assertEquals(0.5f, program.shadowSize());
        assertEquals(List.of(), program.unsupportedFeatures());
    }

    @Test
    void garbledShadowSizeRefusesTheModelNamingTheField() {
        CemParseException e = assertThrows(CemParseException.class, () ->
                CemModelParser.parse("wolf",
                        "{ \"shadowSize\": \"big\", \"models\": [] }"));
        assertTrue(e.getMessage().contains("shadowSize"), e.getMessage());
    }
}

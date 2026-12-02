package org.soutalab.facet.core.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The draw record's shape (pack conversion audit P0-4): the eight per-draw
 * fields at their std430 offsets, the seats the lowering and the executor
 * share, and the header that redirects every field reference at the draw's
 * own record. The layout is computed in {@link PackDrawData}, so the test
 * pins the arithmetic the audit's design fixed, not a measured shader.
 */
class PackDrawDataTest {

    @Test
    void theRecordCarriesTheEightPerDrawFieldsAtStd430Offsets() {
        assertEquals(8, PackDrawData.FIELDS.size());
        String[][] expected = {
                {"iris_ModelViewMatrix", "mv", "mat4", "0", "64"},
                {"iris_ModelViewMatrixInverse", "mvInverse", "mat4", "64", "64"},
                {"iris_NormalMatrix", "normal", "mat3", "128", "48"},
                {"iris_ProjectionMatrix", "proj", "mat4", "176", "64"},
                {"iris_ProjectionMatrixInverse", "projInverse", "mat4", "240", "64"},
                {"iris_ColorModulator", "colorModulator", "vec4", "304", "16"},
                {"renderStage", "renderStage", "int", "320", "4"},
                {"currentRenderedItemId", "renderedItemId", "int", "324", "4"},
        };
        for (int i = 0; i < expected.length; i++) {
            PackDrawData.Field field = PackDrawData.FIELDS.get(i);
            assertEquals(expected[i][0], field.planName(), "field " + i + " plan name");
            assertEquals(expected[i][1], field.member(), "field " + i + " member");
            assertEquals(expected[i][2], field.glslType(), "field " + i + " type");
            assertEquals(Integer.parseInt(expected[i][3]), field.offsetBytes(),
                    "field " + i + " offset");
            assertEquals(Integer.parseInt(expected[i][4]), field.sizeBytes(),
                    "field " + i + " size");
            assertEquals(field.offsetBytes(), PackDrawData.offsetOf(field.planName()),
                    "offsetOf disagrees with the table for " + field.planName());
            assertTrue(PackDrawData.isDrawField(field.planName()),
                    field.planName() + " is not a draw field");
        }
        // 328 used bytes rounded up to the record's 16-byte alignment.
        assertEquals(336, PackDrawData.STRIDE_BYTES);
        assertEquals(47, PackDrawData.BINDING);
        assertEquals(8, PackDrawData.PUSH_OFFSET_BYTES);
    }

    @Test
    void frameFieldsAreNotDrawFields() {
        for (String frame : new String[]{"gbufferModelView", "shadowProjection",
                "cameraPosition", "iris_ProjectionMatrixInverse2"}) {
            assertFalse(PackDrawData.isDrawField(frame), frame + " became a draw field");
            assertEquals(-1, PackDrawData.offsetOf(frame));
            assertNull(PackDrawData.field(frame));
        }
        assertFalse(PackDrawData.isDrawField(null));
        assertEquals(-1, PackDrawData.offsetOf(null));
        assertNull(PackDrawData.field(null));
    }

    @Test
    void theHeaderDeclaresTheRecordThePushIndexAndOneDefinePerField() {
        String header = PackDrawData.headerGlsl();
        assertTrue(header.contains("struct FacetDrawDataRecord {"),
                "the header carries no record struct");
        for (PackDrawData.Field field : PackDrawData.FIELDS) {
            assertTrue(header.contains(field.glslType() + " " + field.member() + ";"),
                    "the struct misses the member for " + field.planName());
            assertTrue(header.contains("#define " + field.planName()
                            + " facetDrawData[facetDrawIndex]." + field.member()),
                    "the header misses the define for " + field.planName());
        }
        assertTrue(header.contains("layout(offset = 8) int facetDrawIndex;"),
                "the draw index is not pushed at offset 8");
        assertTrue(header.contains(
                        "layout(set = 0, binding = 47, std430) readonly buffer"
                                + " FacetDrawDataBuffer {"),
                "the record array is not declared at set 0 binding 47");
        // The struct body names members only: a plan name inside it would be
        // rewritten by the field's own define when a real compiler reads it.
        String struct = header.substring(header.indexOf("struct FacetDrawDataRecord"),
                header.indexOf("};"));
        for (PackDrawData.Field field : PackDrawData.FIELDS) {
            if (field.member().equals(field.planName())) {
                // renderStage's member keeps the field's own name; its
                // declaration precedes the define, so the define never
                // rewrites it - the hazard is a pack shader's LOCAL of the
                // same name, not this declaration.
                continue;
            }
            assertFalse(struct.contains(field.planName()),
                    "the struct body names the plan field " + field.planName());
        }
    }
}

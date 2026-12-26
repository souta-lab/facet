package org.soutalab.facet.core.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@link PackDrawData.Field} is the frozen entry of the per-draw record
 * table: the only producer is the nine-entry {@link PackDrawData#FIELDS}
 * list, every entry named, typed, and seated inside the 352-byte record.
 * A directly built entry outside that contract is refused by name where
 * it freezes instead of surfacing later as a broken header define or an
 * out-of-record executor patch.
 */
class PackDrawDataFieldFrozenEntryContractTest {

    @Test
    void aFieldOutsideTheFrozenTableContractIsRefusedByName() {
        assertRefused(null, "mv", "mat4", 0, 64, "planName");
        assertRefused(" ", "mv", "mat4", 0, 64, "planName");
        assertRefused("iris_ModelViewMatrix", null, "mat4", 0, 64, "member");
        assertRefused("iris_ModelViewMatrix", "", "mat4", 0, 64, "member");
        assertRefused("iris_ModelViewMatrix", "mv", null, 0, 64, "glslType");
        assertRefused("iris_ModelViewMatrix", "mv", " ", 0, 64, "glslType");
        assertRefused("iris_ModelViewMatrix", "mv", "mat4", -1, 64, "offsetBytes");
        assertRefused("iris_ModelViewMatrix", "mv", "mat4", 0, 0, "sizeBytes");
        assertRefused("iris_ModelViewMatrix", "mv", "mat4", 0, -64, "sizeBytes");
        assertRefused("entityColor", "overlay", "vec4", 344, 16, "inside");
        assertRefused("entityColor", "overlay", "vec4", Integer.MAX_VALUE, 16, "inside");
    }

    @Test
    void everyFrozenTableEntryFreezesUnchanged() {
        assertEquals(9, PackDrawData.FIELDS.size());
        for (PackDrawData.Field field : PackDrawData.FIELDS) {
            PackDrawData.Field rebuilt = new PackDrawData.Field(field.planName(),
                    field.member(), field.glslType(), field.offsetBytes(), field.sizeBytes());
            assertEquals(field, rebuilt);
            assertTrue(field.offsetBytes() + field.sizeBytes() <= PackDrawData.STRIDE_BYTES,
                    field.planName() + " escapes the draw record");
        }
        // The last seat ends exactly at the stride and still freezes.
        assertEquals(PackDrawData.STRIDE_BYTES,
                new PackDrawData.Field("entityColor", "overlay", "vec4", 336, 16).offsetBytes() + 16);
    }

    private static void assertRefused(String planName, String member, String glslType,
                                      int offsetBytes, int sizeBytes, String named) {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> new PackDrawData.Field(planName, member, glslType, offsetBytes, sizeBytes));
        assertTrue(refused.getMessage().contains(named),
                "refusal does not name " + named + ": " + refused.getMessage());
    }
}

package org.soutalab.facet.core.cem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.mcpatcher.PackResourceSource;

/**
 * A skipped CEM model is reported by its path and reason (the reload-time
 * "Rejected invalid CEM .jem" warning names both), so the frozen entry
 * refuses a null or blank path or reason by name instead of freezing an
 * entry that names no file or no cause. The scan's own producers always
 * pass a found .jem path and a named reason; an exception with a blank
 * message is recorded by its class name rather than as a blank reason.
 */
class CemSkippedModelFrozenEntryContractTest {

    @Test
    void refusesNullOrBlankPathByName() {
        IllegalArgumentException nullPath = assertThrows(IllegalArgumentException.class,
                () -> new CemPackScanner.SkippedModel(null, "bad model"));
        assertTrue(nullPath.getMessage().contains("path"), nullPath.getMessage());
        IllegalArgumentException blankPath = assertThrows(IllegalArgumentException.class,
                () -> new CemPackScanner.SkippedModel("  ", "bad model"));
        assertTrue(blankPath.getMessage().contains("path"), blankPath.getMessage());
    }

    @Test
    void refusesNullOrBlankReasonByName() {
        String path = "assets/minecraft/optifine/cem/cow.jem";
        IllegalArgumentException nullReason = assertThrows(IllegalArgumentException.class,
                () -> new CemPackScanner.SkippedModel(path, null));
        assertTrue(nullReason.getMessage().contains("reason"), nullReason.getMessage());
        IllegalArgumentException blankReason = assertThrows(IllegalArgumentException.class,
                () -> new CemPackScanner.SkippedModel(path, " "));
        assertTrue(blankReason.getMessage().contains("reason"), blankReason.getMessage());
    }

    @Test
    void namedSkippedModelStillFreezes() {
        CemPackScanner.SkippedModel skipped = new CemPackScanner.SkippedModel(
                "assets/minecraft/optifine/cem/cow.jem", "bad model");
        assertEquals("assets/minecraft/optifine/cem/cow.jem", skipped.path());
        assertEquals("bad model", skipped.reason());
    }

    @Test
    void blankExceptionMessageIsRecordedByClassNameNotAsBlankReason() {
        PackResourceSource pack = new PackResourceSource() {
            @Override
            public List<String> paths() {
                return List.of("assets/minecraft/optifine/cem/cow.jem");
            }

            @Override
            public byte[] read(String path) throws IOException {
                throw new IOException(" ");
            }
        };
        CemPackScanner.Result result = CemPackScanner.scan(pack);
        assertEquals(1, result.skipped().size());
        assertFalse(result.skipped().get(0).reason().isBlank(),
                result.skipped().get(0).reason());
        assertTrue(result.skipped().get(0).reason().contains("IOException"),
                result.skipped().get(0).reason());
    }
}

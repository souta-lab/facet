package org.soutalab.facet.shader.shaderpack.option.menu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

/**
 * A built menu screen froze its column-count Optional and a sub-screen
 * its screen id unchecked: a null Optional only surfaced as an unnamed
 * NullPointerException when the menu later asked for the column count,
 * and a null screen id was stored as a frozen identity no link target
 * can match. The container only ever passes
 * {@code Optional.ofNullable(...)} column counts and map-key screen ids
 * from shaders.properties, so neither null is a legal state. Both are
 * refused by name where they freeze; present and absent column counts
 * and real screen ids stay legal.
 */
class OptionMenuScreenFrozenEntryContractTest {

    @Test
    void nullColumnCountIsRefusedByName() {
        NullPointerException error = assertThrows(NullPointerException.class,
            () -> new OptionMenuElementScreen(null, null, null, List.of(), null));
        assertTrue(error.getMessage().contains("columnCount"), error.getMessage());
    }

    @Test
    void nullScreenIdIsRefusedByName() {
        NullPointerException error = assertThrows(NullPointerException.class,
            () -> new OptionMenuSubElementScreen(null, null, null, null, List.of(), Optional.empty()));
        assertTrue(error.getMessage().contains("screenId"), error.getMessage());
    }

    @Test
    void presentAndAbsentColumnCountsAndRealScreenIdStayLegal() {
        assertEquals(3,
            new OptionMenuElementScreen(null, null, null, List.of(), Optional.of(3)).getColumnCount());
        assertEquals(2,
            new OptionMenuElementScreen(null, null, null, List.of(), Optional.empty()).getColumnCount());
        assertEquals("general",
            new OptionMenuSubElementScreen("general", null, null, null, List.of(), Optional.empty()).screenId);
    }
}

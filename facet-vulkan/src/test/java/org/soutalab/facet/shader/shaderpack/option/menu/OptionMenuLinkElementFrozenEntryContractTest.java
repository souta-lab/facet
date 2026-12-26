package org.soutalab.facet.shader.shaderpack.option.menu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The link menu element froze its target screen id unchecked: a null
 * was silently recorded as a dangling link target, warned as "[null]",
 * and its row dropped at render time, though the menu factory only
 * builds link elements from the text inside a "[...]" token, which is
 * never null. The null is refused by name where the element freezes; a
 * real target stays legal.
 */
class OptionMenuLinkElementFrozenEntryContractTest {

    @Test
    void nullTargetScreenIdIsRefusedByName() {
        NullPointerException error = assertThrows(NullPointerException.class,
            () -> new OptionMenuLinkElement(null));
        assertTrue(error.getMessage().contains("targetScreenId"), error.getMessage());
    }

    @Test
    void realTargetScreenIdStaysLegal() {
        assertEquals("general", new OptionMenuLinkElement("general").targetScreenId);
    }
}

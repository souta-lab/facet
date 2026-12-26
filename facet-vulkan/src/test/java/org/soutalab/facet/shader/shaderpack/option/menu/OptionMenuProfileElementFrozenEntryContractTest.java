package org.soutalab.facet.shader.shaderpack.option.menu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.shaderpack.option.OptionSet;
import org.soutalab.facet.shader.shaderpack.option.ProfileSet;
import org.soutalab.facet.shader.shaderpack.option.values.MutableOptionValues;

/**
 * A profile menu element freezes its profile set, option set and applied
 * values unchecked: a null table only surfaced as an unnamed
 * NullPointerException when the screen first drew or cycled the profile
 * row, though the menu factory always supplies all three. Each null is
 * refused by name where the element freezes; real tables (an empty
 * profile set included) stay legal.
 */
class OptionMenuProfileElementFrozenEntryContractTest {

    private static ProfileSet profiles() {
        return new ProfileSet(new LinkedHashMap<>());
    }

    private static OptionSet options() {
        return OptionSet.builder().build();
    }

    @Test
    void nullProfilesRefusedByName() {
        OptionSet options = options();
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new OptionMenuProfileElement(null, options,
                        new MutableOptionValues(options, Map.of())));
        assertTrue(e.getMessage().contains("profiles"), e.getMessage());
    }

    @Test
    void nullOptionsRefusedByName() {
        OptionSet options = options();
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new OptionMenuProfileElement(profiles(), null,
                        new MutableOptionValues(options, Map.of())));
        assertTrue(e.getMessage().contains("options"), e.getMessage());
    }

    @Test
    void nullPackAppliedValuesRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new OptionMenuProfileElement(profiles(), options(), null));
        assertTrue(e.getMessage().contains("packAppliedValues"), e.getMessage());
    }

    @Test
    void realTablesStayLegal() {
        ProfileSet profiles = profiles();
        OptionSet options = options();
        OptionMenuProfileElement element = new OptionMenuProfileElement(profiles, options,
                new MutableOptionValues(options, Map.of()));
        assertSame(profiles, element.profiles);
        assertSame(options, element.options);
        assertEquals(0, element.profiles.size());
        assertFalse(element.isChanged(Map.of()));
    }
}

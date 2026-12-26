package org.soutalab.facet.forge.ui;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.forge.ui.OptionEntry.ConfigTarget;
import org.soutalab.facet.forge.ui.OptionEntry.ToggleOption;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An option entry freezes its side-effect flags at construction. A null or
 * empty flags set stays legal and means no flags, but a set containing a
 * null element must be refused by name there, not die as an unnamed NPE
 * inside {@code EnumSet.copyOf}.
 */
class OptionEntryFlagsFrozenEntryContractTest {

    private static ToggleOption toggle(Set<OptionFlag> flags) {
        AtomicBoolean backing = new AtomicBoolean(true);
        return new ToggleOption("test.toggle", "test.tooltip", ConfigTarget.FACET,
                flags, backing::get, backing::set);
    }

    @Test
    void nullFlagElementIsRefusedByName() {
        Set<OptionFlag> onlyNull = new HashSet<>();
        onlyNull.add(null);
        NullPointerException only = assertThrows(NullPointerException.class,
                () -> toggle(onlyNull));
        assertEquals("flags element", only.getMessage());

        Set<OptionFlag> mixed = new HashSet<>();
        mixed.add(OptionFlag.REQUIRES_RESTART);
        mixed.add(null);
        NullPointerException mixedFailure = assertThrows(NullPointerException.class,
                () -> toggle(mixed));
        assertEquals("flags element", mixedFailure.getMessage());
    }

    @Test
    void nullAndEmptyFlagsStayLegal() {
        assertTrue(toggle(null).getFlags().isEmpty());
        assertTrue(toggle(EnumSet.noneOf(OptionFlag.class)).getFlags().isEmpty());
        assertTrue(toggle(new HashSet<>()).getFlags().isEmpty());
    }

    @Test
    void realFlagsStayFrozenAndCopied() {
        Set<OptionFlag> source = new HashSet<>();
        source.add(OptionFlag.REQUIRES_RENDERER_RELOAD);
        ToggleOption entry = toggle(source);
        source.add(OptionFlag.REQUIRES_RESTART);
        assertEquals(EnumSet.of(OptionFlag.REQUIRES_RENDERER_RELOAD), entry.getFlags());
        assertThrows(UnsupportedOperationException.class,
                () -> entry.getFlags().add(OptionFlag.REQUIRES_RESTART));
        assertEquals(EnumSet.of(OptionFlag.REQUIRES_RESTART),
                toggle(EnumSet.of(OptionFlag.REQUIRES_RESTART)).getFlags());
    }
}

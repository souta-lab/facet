package org.soutalab.facet.patch;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code PatchGroups.GROUPS} and {@code GROUP_OF_MIXIN} — the table
 * deciding which mixins are applied together and which groups may
 * never be quarantined — were plain {@code LinkedHashMap}s filled
 * once in the static block and only read after, so a stray write
 * could move a mixin into a quarantinable group (or drop a group)
 * for every later gate decision in the process. Both tables are now
 * frozen once the table is built (the builders are cleared, so no
 * writable alias to the rows remains, and late registration fails
 * loudly); the rows, the table order {@code groups()} promises and
 * the {@code of}/{@code isEssential} rulings are unchanged. Not
 * {@code Map.copyOf}: its iteration order is unspecified, and group
 * order is part of the contract.
 */
class PatchGroupsFrozenTablesContractTest {

    @Test
    void tablesHoldEveryRowInTableOrder() {
        // The one group-census pin, independent of the table: groups() is
        // built from GROUPS.keySet(), so comparing the two could never fail.
        assertEquals(13, PatchGroups.GROUPS.size());
        assertEquals(PatchGroups.GROUPS.values().stream().mapToInt(group -> group.members().size()).sum(),
                PatchGroups.GROUP_OF_MIXIN.size());
        assertEquals(PatchGroups.groups(), List.copyOf(PatchGroups.GROUPS.keySet()));
        assertEquals("mechanism", PatchGroups.GROUPS.keySet().iterator().next());
        assertEquals("textures", PatchGroups.GROUP_OF_MIXIN.get("core.RenderItemMixin"));
        assertEquals("textures", PatchGroups.GROUP_OF_MIXIN.get("features.textures.RenderItemMixin"));
        assertEquals("tweaks", PatchGroups.GROUP_OF_MIXIN.get("core.MixinDirection"));
        assertEquals("sky", PatchGroups.GROUP_OF_MIXIN.get("core.ForgeCloudCellsMixin"));
        assertTrue(PatchGroups.GROUPS.get("mechanism").essential());
        assertFalse(PatchGroups.GROUPS.get("tweaks").essential());
        assertEquals("renderer core", PatchGroups.GROUPS.get("mechanism").title());
        // Every member row points back at the group that lists it.
        for (PatchGroups.Group group : PatchGroups.GROUPS.values()) {
            for (String member : group.members()) {
                assertEquals(group.id(), PatchGroups.GROUP_OF_MIXIN.get(member), member);
            }
        }
    }

    @Test
    void tablesRefuseWrites() {
        assertThrows(UnsupportedOperationException.class,
                () -> PatchGroups.GROUPS.put("tweaks", PatchGroups.GROUPS.get("mechanism")));
        assertThrows(UnsupportedOperationException.class,
                () -> PatchGroups.GROUPS.remove("mechanism"));
        assertThrows(UnsupportedOperationException.class,
                () -> PatchGroups.GROUPS.clear());
        assertThrows(UnsupportedOperationException.class,
                () -> PatchGroups.GROUP_OF_MIXIN.put("core.RenderItemMixin", "tweaks"));
        assertThrows(UnsupportedOperationException.class,
                () -> PatchGroups.GROUP_OF_MIXIN.remove("core.RenderItemMixin"));
        assertThrows(UnsupportedOperationException.class,
                () -> PatchGroups.GROUP_OF_MIXIN.clear());
        // A group's membership is a frozen copy, not a view of the
        // builder list.
        assertThrows(UnsupportedOperationException.class,
                () -> PatchGroups.GROUPS.get("mechanism").members().add("core.NoSuchMixin"));
        assertThrows(UnsupportedOperationException.class,
                () -> PatchGroups.GROUPS.get("mechanism").members().remove(0));
    }

    @Test
    void rulingsUnchanged() {
        assertEquals("textures", PatchGroups.of("core.RenderItemMixin"));
        assertEquals("sky", PatchGroups.of("org.soutalab.facet.forge.mixin.core.ForgeCloudCellsMixin"));
        assertEquals("mechanism", PatchGroups.of("core.NotInTheTableMixin"));
        assertEquals("mechanism", PatchGroups.of(null));
        assertTrue(PatchGroups.isEssential("mechanism"));
        assertFalse(PatchGroups.isEssential("tweaks"));
        assertFalse(PatchGroups.isEssential("no-such-group"));
        assertTrue(PatchGroups.isKnown("tweaks"));
        assertFalse(PatchGroups.isKnown("no-such-group"));
        assertNull(PatchGroups.get("no-such-group"));
        assertEquals("renderer core", PatchGroups.title("mechanism"));
        assertEquals("no-such-group", PatchGroups.title("no-such-group"));
        assertEquals("", PatchGroups.cost("no-such-group"));
    }
}

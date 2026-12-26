package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A resolved face froze its winning rule, slot and tile unguarded, even
 * though {@code resolve()} only ever wins with a real rule, a slot inside
 * that rule's tile table, the exact tile in that slot, and never a
 * {@code <skip>} slot. A desynced entry died unnamed in
 * {@code useDefaultTexture()} / a consumer's {@code tiles().get(slot)}, or
 * silently rendered a tile from another slot. It is now refused by name
 * at construction.
 */
class CtmResolverResolvedFrozenEntryContractTest {

    private static ScannedCtmRule rule(List<TileRef> tiles) {
        CtmRule grammar = new CtmRule(CtmRule.Method.FIXED, List.of(0), CtmRule.Connect.NONE,
                List.of(), List.of(), List.of(), List.of(), List.of(),
                Integer.MIN_VALUE, Integer.MAX_VALUE, new int[] {1},
                "ctm/rule.properties", true, 1, false, 0, List.of(), 0);
        return new ScannedCtmRule(grammar, tiles, 1, 1, List.of(),
                "assets/minecraft/mcpatcher/ctm/rule.properties",
                List.of(), false, false);
    }

    private static ScannedCtmRule twoTiles() {
        return rule(List.of(TileRef.sprite("a.png"), TileRef.DEFAULT_REF));
    }

    @Test
    void nullRuleOrTileIsRefusedByName() {
        IllegalArgumentException noRule = assertThrows(IllegalArgumentException.class,
                () -> new CtmResolver.Resolved(null, 0, TileRef.sprite("a.png")));
        assertTrue(noRule.getMessage().contains("scanned"), noRule.getMessage());

        IllegalArgumentException noTile = assertThrows(IllegalArgumentException.class,
                () -> new CtmResolver.Resolved(twoTiles(), 0, null));
        assertTrue(noTile.getMessage().contains("tile"), noTile.getMessage());
    }

    @Test
    void slotOutsideTheWinningRulesTilesIsRefusedByName() {
        assertThrows(IllegalArgumentException.class,
                () -> new CtmResolver.Resolved(twoTiles(), -1, TileRef.sprite("a.png")));
        assertThrows(IllegalArgumentException.class,
                () -> new CtmResolver.Resolved(twoTiles(), 2, TileRef.sprite("a.png")));
        assertThrows(IllegalArgumentException.class,
                () -> new CtmResolver.Resolved(rule(null), 0, TileRef.sprite("a.png")));
    }

    @Test
    void tileFromAnotherSlotIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new CtmResolver.Resolved(twoTiles(), 0, TileRef.DEFAULT_REF));
        assertTrue(e.getMessage().contains("slot 0"), e.getMessage());
    }

    @Test
    void skipTileNeverWins() {
        ScannedCtmRule rule = rule(List.of(TileRef.SKIP_REF, TileRef.sprite("a.png")));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new CtmResolver.Resolved(rule, 0, TileRef.SKIP_REF));
        assertTrue(e.getMessage().contains("<skip>"), e.getMessage());
    }

    @Test
    void winningEntriesStayExact() {
        CtmResolver.Resolved sprite = new CtmResolver.Resolved(
                twoTiles(), 0, TileRef.sprite("a.png"));
        assertEquals(0, sprite.slot());
        assertEquals("a.png", sprite.tile().path());
        assertFalse(sprite.useDefaultTexture());

        CtmResolver.Resolved fallback = new CtmResolver.Resolved(
                twoTiles(), 1, TileRef.DEFAULT_REF);
        assertEquals(1, fallback.slot());
        assertTrue(fallback.useDefaultTexture());
    }
}

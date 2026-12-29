package org.soutalab.facet.forge.terrain;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.forge.mixin.features.textures.TextureAtlasSpriteMixin;
import org.soutalab.facet.impl.extensions.SpriteExtension;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The catch-up contract of seat 3A (NEON-PORTAL-B2-RULING-2026-11-30 section 4.1).
 * The visible-only gate consumes each sprite's activity flag once per client tick
 * ({@code TextureMap.updateAnimations}), and one render frame can run several
 * catch-up ticks back to back. The resident sprites' flags must therefore be re-fed
 * at the head of every animation pass - the production shape after the ruling, where
 * {@code TextureAtlasMixin.facet$animateOnlyVisible} calls
 * {@code FacetTerrainDriver.markAnimatedTexturesActive()} before its loop - not once
 * per render frame from {@code setupTerrain}, which is what dropped the resident
 * sprites on every catch-up tick after the first.
 * <p>
 * The flag under test is the production one: {@link TextureAtlasSpriteMixin} itself,
 * instantiated directly because a unit test has no mixin runtime - its
 * {@code celeritas$markActive}/{@code celeritas$shouldUpdate} are the exact methods
 * the merged sprite class runs. The feed mirrors the driver's loop shape (the ledger's
 * active set, marked through the same extension calls), and the consume loop mirrors
 * the gate's pass. No render frame - no {@code setupTerrain} - runs between the
 * passes below; that absence is the condition under test.
 */
class AnimationTickCatchupContractTest {

    private static final long SECTION = 7L;
    private static final int PORTAL = 3;
    private static final int EXTERNAL = 4;

    /** One sprite's activity flag, the production consume-once implementation. */
    private static SpriteExtension flag() {
        return new TextureAtlasSpriteMixin() {
        };
    }

    /** The driver's feed shape: every texture the ledger holds active is marked. */
    private static void feed(AnimatedTextureActivity activity, Map<Integer, SpriteExtension> sprites) {
        activity.forEachActive(index -> {
            SpriteExtension sprite = sprites.get(index);
            if (sprite != null) {
                sprite.celeritas$markActive();
            }
        });
    }

    @Test
    void residentSpriteTicksOnEveryCatchUpPass() {
        AnimatedTextureActivity activity = new AnimatedTextureActivity();
        activity.setSection(SECTION, new int[]{PORTAL});
        Map<Integer, SpriteExtension> sprites = new HashMap<>();
        SpriteExtension portal = flag();
        SpriteExtension external = flag();
        sprites.put(PORTAL, portal);
        sprites.put(EXTERNAL, external);
        // The non-resident sprite's only feed is the one-shot marking side effects give
        // it (a build-time UV query, an item render): marked once, before the passes.
        external.celeritas$markActive();

        // Three animation passes with no render frame in between - one frame's catch-up
        // ticks. The feed runs at the head of every pass, as the gate now does.
        for (int pass = 1; pass <= 3; pass++) {
            feed(activity, sprites);
            assertTrue(portal.celeritas$shouldUpdate(),
                    "resident sprite dropped on catch-up pass " + pass);
            if (pass == 1) {
                assertTrue(external.celeritas$shouldUpdate(),
                        "the one-shot marking is consumed by the first pass");
            } else {
                assertFalse(external.celeritas$shouldUpdate(),
                        "non-resident sprite must stay consumed on pass " + pass);
            }
        }
    }

    @Test
    void withoutThePerPassFeedTheResidentSpriteDropsAfterTheFirstPass() {
        // The asymmetry the fix removes, pinned so the contract above cannot be
        // "satisfied" by a flag that simply stays set: the flag is consume-once, so a
        // feed that runs once per render frame (the pre-ruling seat in setupTerrain)
        // covers exactly one of a frame's catch-up ticks.
        AnimatedTextureActivity activity = new AnimatedTextureActivity();
        activity.setSection(SECTION, new int[]{PORTAL});
        Map<Integer, SpriteExtension> sprites = new HashMap<>();
        SpriteExtension portal = flag();
        sprites.put(PORTAL, portal);

        feed(activity, sprites);
        assertTrue(portal.celeritas$shouldUpdate(), "the fed pass ticks");
        assertFalse(portal.celeritas$shouldUpdate(),
                "no second feed, no second tick - the drop seat 3A measured");
    }

    @Test
    void retiredResidentSpriteStopsBeingFed() {
        AnimatedTextureActivity activity = new AnimatedTextureActivity();
        activity.setSection(SECTION, new int[]{PORTAL});
        Map<Integer, SpriteExtension> sprites = new HashMap<>();
        SpriteExtension portal = flag();
        sprites.put(PORTAL, portal);

        feed(activity, sprites);
        assertTrue(portal.celeritas$shouldUpdate());
        activity.removeSection(SECTION);
        feed(activity, sprites);
        assertFalse(portal.celeritas$shouldUpdate(),
                "once the section leaves the store, the per-pass feed no longer marks it");
    }
}

package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.hal.PresentEngine;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The post-chain generation discipline (0.3 harvest S5-T06).
 * <p>
 * The 0.3 form drove a {@code VulkanPostChain} object through build / rebuild / close and asserted
 * on its generation counter. The current tree has no such object: the pack frame's target chain
 * lives in {@link GllessFrameTarget}'s image pairs, and the discipline the 0.3 contract protected
 * survives there in a different shape - the pair generation advances <em>both</em> when a pair is
 * created and when its images are retired, so a handle borrowed from an older pair can never be
 * mistaken for the live one, and a borrow whose lender retired its generation is forgotten before
 * a fresh borrow is taken.
 * <p>
 * Execution form: the generation counter, its advance step and the stale-borrow
 * release are driven directly on an unconstructed target. The creation and
 * retirement seats that take the next generation, and the fresh-borrow path
 * after the stale release, need a live device / present engine and are
 * structural, documented here per AGENTS.md.
 */
class PostChainGenerationContractTest {

    private static GllessFrameTarget target() throws Exception {
        GllessFrameTarget target = TestInstances.allocate(GllessFrameTarget.class);
        setField(target, "chainPairs",
                new it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<>());
        return target;
    }

    @Test
    void creationAndRetirementBothAdvanceThePairGeneration() throws Exception {
        assertEquals(1L, GllessFrameTarget.facet$nextPairGeneration(0L));
        assertEquals(42L, GllessFrameTarget.facet$nextPairGeneration(41L),
                "every advance moves the generation, never reissues a value");

        GllessFrameTarget target = target();
        assertEquals(0L, target.chainPairGenerationTotal());
        assertEquals(0L, target.chainPairGeneration(1234L),
                "an identity with no pair yet reads generation 0");

        Method next = GllessFrameTarget.class.getDeclaredMethod("nextChainPairGeneration");
        next.setAccessible(true);
        long created = (Long) next.invoke(target);
        long retired = (Long) next.invoke(target);
        assertTrue(retired > created,
                "retiring the images advances the pair generation past the creation value,"
                        + " so a retired pair's borrow can never read as live");
        assertEquals(retired, target.chainPairGenerationTotal());
    }

    @Test
    void aStaleBorrowIsForgottenBeforeAFreshOneIsTaken() throws Exception {
        GllessFrameTarget target = target();
        target.releasePresentBorrow();
        assertNull(target.borrowedPresentImage(), "releasing with no borrow is a no-op");

        // A borrow whose lender retired its generation: invalid, not live,
        // and release forgets it outright so the fresh-borrow path starts
        // from no borrow rather than borrowing over the retired generation.
        PresentEngine.BorrowedImage stale = TestInstances.allocate(PresentEngine.BorrowedImage.class);
        assertFalse(stale.isValid());
        setField(target, "presentBorrow", stale);
        assertFalse(target.hasLivePresentBorrow(),
                "a live borrow is validity-checked against its lender's generation");
        target.releasePresentBorrow();
        assertNull(target.borrowedPresentImage(),
                "the stale borrow is released before any fresh borrow path runs");
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}

package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The four entity-overlay world sections ({@code entityGlowing},
 * {@code armorGlint}, {@code spiderEyes}, {@code item}) are depth counters the
 * {@link FramePassTimings#begin}/{@link FramePassTimings#end} name dispatch
 * drives, answerable with the timings off - the same rule the capture seat's
 * classification reads the other world sections by. Each name must toggle its
 * own counter only, the depth form must hold under nesting, and a section left
 * open by one name must not leak into another accessor's answer.
 */
class FramePassTimingsOverlaySectionsTest {

    @Test
    void eachOverlayNameTogglesOnlyItsOwnSection() {
        FramePassTimings.begin("entityGlowing");
        try {
            assertTrue(FramePassTimings.entityGlowingSectionActive());
            assertFalse(FramePassTimings.armorGlintSectionActive());
            assertFalse(FramePassTimings.spiderEyesSectionActive());
            assertFalse(FramePassTimings.itemSectionActive());
            assertFalse(FramePassTimings.entitiesSectionActive());
        } finally {
            FramePassTimings.end("entityGlowing");
        }
        assertFalse(FramePassTimings.entityGlowingSectionActive());

        FramePassTimings.begin("armorGlint");
        try {
            assertTrue(FramePassTimings.armorGlintSectionActive());
            assertFalse(FramePassTimings.entityGlowingSectionActive());
            assertFalse(FramePassTimings.spiderEyesSectionActive());
            assertFalse(FramePassTimings.itemSectionActive());
        } finally {
            FramePassTimings.end("armorGlint");
        }
        assertFalse(FramePassTimings.armorGlintSectionActive());

        FramePassTimings.begin("spiderEyes");
        try {
            assertTrue(FramePassTimings.spiderEyesSectionActive());
            assertFalse(FramePassTimings.armorGlintSectionActive());
        } finally {
            FramePassTimings.end("spiderEyes");
        }
        assertFalse(FramePassTimings.spiderEyesSectionActive());

        FramePassTimings.begin("item");
        try {
            assertTrue(FramePassTimings.itemSectionActive());
            // item shares the length-4 name bucket with hand: opening it must
            // not touch the hand counter, and vice versa below.
            assertFalse(FramePassTimings.handSectionActive());
        } finally {
            FramePassTimings.end("item");
        }
        assertFalse(FramePassTimings.itemSectionActive());
    }

    @Test
    void nestedBracketsHoldUntilBalanced() {
        // The outline pass can itself drive layer and item draws: nesting
        // entityGlowing around armorGlint must keep both open until their own
        // closes, so the classification arm order (glowing first) is what
        // decides, not an accidental early close.
        FramePassTimings.begin("entityGlowing");
        FramePassTimings.begin("armorGlint");
        try {
            assertTrue(FramePassTimings.entityGlowingSectionActive());
            assertTrue(FramePassTimings.armorGlintSectionActive());
        } finally {
            FramePassTimings.end("armorGlint");
        }
        assertTrue(FramePassTimings.entityGlowingSectionActive());
        assertFalse(FramePassTimings.armorGlintSectionActive());
        FramePassTimings.end("entityGlowing");
        assertFalse(FramePassTimings.entityGlowingSectionActive());

        // And the same name nested twice (an item render recursing into
        // renderItem) stays open until the second close.
        FramePassTimings.begin("item");
        FramePassTimings.begin("item");
        FramePassTimings.end("item");
        try {
            assertTrue(FramePassTimings.itemSectionActive());
        } finally {
            FramePassTimings.end("item");
        }
        assertFalse(FramePassTimings.itemSectionActive());
    }
}

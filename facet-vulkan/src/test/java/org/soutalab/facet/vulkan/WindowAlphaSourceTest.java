package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which copy sources owe the default framebuffer's alpha rule (issue #1178). GL's default framebuffer has no
 * alpha bits, so a copy out of GL name 0 yields alpha 1 whatever the colour attachment held. In the GL-less
 * route two images stand in for name 0: the frame image (main route) and the default pair's image (the route
 * {@code GuiMainMenu.renderSkybox} takes after unbinding the main framebuffer). The predicate once matched
 * only the frame image, so the panorama's copies out of the default pair served alpha &asymp;0.43 into the
 * panorama texture and its SRC_ALPHA composite darkened the title screen.
 */
class WindowAlphaSourceTest {
    private static final long FRAME = 0x1000L;
    private static final long DEFAULT_PAIR = 0x2000L;
    private static final long CHAIN_PAIR = 0x3000L;

    @Test
    void frameImageUnderNameZeroIsAWindowSource() {
        assertTrue(TextureCopyService.windowAlphaSource(0, 0L, FRAME, DEFAULT_PAIR, FRAME));
    }

    @Test
    void defaultPairImageUnderNameZeroIsAWindowSource() {
        // The panorama case: at copy time the current target is the pair's own binding, not 0, so the
        // frame-image arm's current-target condition must not gate this arm.
        assertTrue(TextureCopyService.windowAlphaSource(0, 7L, FRAME, DEFAULT_PAIR, DEFAULT_PAIR));
        assertTrue(TextureCopyService.windowAlphaSource(0, 0L, FRAME, DEFAULT_PAIR, DEFAULT_PAIR));
    }

    @Test
    void aGameFramebufferKeepsItsAlpha() {
        // A chain pair is a game framebuffer: it has the alpha channel the game asked for, so a copy
        // that reads it as that framebuffer (not as a name-0 resolution) keeps its alpha.
        assertFalse(TextureCopyService.windowAlphaSource(0, 7L, FRAME, DEFAULT_PAIR, CHAIN_PAIR, false));
        assertFalse(TextureCopyService.windowAlphaSource(0, 7L, FRAME, DEFAULT_PAIR, CHAIN_PAIR));
        assertFalse(TextureCopyService.windowAlphaSource(3, 0L, FRAME, DEFAULT_PAIR, FRAME));
        assertFalse(TextureCopyService.windowAlphaSource(3, 0L, FRAME, DEFAULT_PAIR, DEFAULT_PAIR));
        assertFalse(TextureCopyService.windowAlphaSource(3, 0L, FRAME, DEFAULT_PAIR, CHAIN_PAIR, true));
    }

    @Test
    void chainPairResolvedFromNameZeroIsAWindowSource() {
        // Seat A1: ownedReadImage has branches that return the chain pair for a read of GL name 0
        // (the panorama's faces route there while the copy binds name 0). The reader's GL source is
        // the default framebuffer, which has no alpha bits, so the origin - not the resolved
        // image - decides: alpha 1 is owed for any image a name-0 read resolved to.
        assertTrue(TextureCopyService.windowAlphaSource(0, 7L, FRAME, DEFAULT_PAIR, CHAIN_PAIR, true));
        assertTrue(TextureCopyService.windowAlphaSource(0, 0L, FRAME, DEFAULT_PAIR, FRAME, true));
        assertTrue(TextureCopyService.windowAlphaSource(0, 7L, FRAME, DEFAULT_PAIR, DEFAULT_PAIR, true));
    }

    @Test
    void opaqueCopySourceKindFollowsTheResolvedImage() {
        // Seat A2: the native opaque copy binds a view, and a view only describes its own image, so
        // the selection follows the resolved image - default pair and chain pair sources must not
        // fall back to the frame image's view.
        assertEquals(TextureCopyService.WINDOW_COPY_SOURCE_FRAME,
                TextureCopyService.windowCopySourceKind(FRAME, FRAME, DEFAULT_PAIR, false));
        assertEquals(TextureCopyService.WINDOW_COPY_SOURCE_DEFAULT_PAIR,
                TextureCopyService.windowCopySourceKind(DEFAULT_PAIR, FRAME, DEFAULT_PAIR, false));
        assertEquals(TextureCopyService.WINDOW_COPY_SOURCE_CHAIN_PAIR,
                TextureCopyService.windowCopySourceKind(CHAIN_PAIR, FRAME, DEFAULT_PAIR, true));
        assertEquals(TextureCopyService.WINDOW_COPY_SOURCE_NONE,
                TextureCopyService.windowCopySourceKind(CHAIN_PAIR, FRAME, DEFAULT_PAIR, false));
        assertEquals(TextureCopyService.WINDOW_COPY_SOURCE_NONE,
                TextureCopyService.windowCopySourceKind(0L, FRAME, DEFAULT_PAIR, false));
    }

    @Test
    void absentImagesNeverMatch() {
        assertFalse(TextureCopyService.windowAlphaSource(0, 0L, 0L, 0L, 0L));
        assertFalse(TextureCopyService.windowAlphaSource(0, 0L, FRAME, 0L, CHAIN_PAIR));
        // The frame-image arm still requires the window to be the current target.
        assertFalse(TextureCopyService.windowAlphaSource(0, 7L, FRAME, DEFAULT_PAIR, FRAME));
    }
}

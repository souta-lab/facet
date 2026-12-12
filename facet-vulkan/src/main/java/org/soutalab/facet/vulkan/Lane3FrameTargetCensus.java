package org.soutalab.facet.vulkan;

/**
 * C-03 seat instrument (q-facet-v040-1613): a process-wide census of which target
 * Lane 3 ({@code VulkanDirectGlSink.submitDraw}) draws actually record into, and of
 * which image the present actually serves, carried on the {@code FACET_VERIFY} line.
 * <p>
 * The decisive C-03 leg (facet-c03leg-1213, jar tip 6883ba447) found the presentation
 * byte-identical to the pre-fix run with every arm at 0px, while the refusal census
 * showed {@code no_frame=0} before and after PR #1593 - so the remaining seat is the
 * bracket between Lane 3's recording target and the frameTarget composition the
 * present serves, and that bracket had no readout at all: the sink knew each draw's
 * target privately, the present knew its source image privately, and no line ever
 * put the two side by side. This census is that line. A re-run leg reads:
 * <ul>
 *   <li>{@code mainDraws} / {@code sideDraws} - accepted Lane 3 draws by target kind
 *       (main = the frame's {@code frameTarget}, side = a guest framebuffer);</li>
 *   <li>{@code heldMain} - main draws diverted into the capture hold instead of
 *       recording directly (they emit at the settle, so they are counted apart);</li>
 *   <li>{@code lastMainColor} / {@code mainColorSwitches} - the colour image of the
 *       main target the draws recorded into, and how often that identity changed
 *       between consecutive main draws (a mid-frame target swap is visible here);</li>
 *   <li>{@code presents} / {@code borrowed} / {@code composed} - presents served,
 *       split by the direct-present borrow path versus the composed (blit) path;</li>
 *   <li>{@code lastPresented} / {@code presentVsDrawTargetMismatch} - the image the
 *       last present served, and how many presents served an image that is not the
 *       colour image the Lane 3 main draws recorded into. A nonzero mismatch is the
 *       composition seat made numeric: draws land in one image, the screen shows
 *       another.</li>
 * </ul>
 * Always on, like the refusal census it sits beside: the cost per draw is a few
 * field writes on the render thread, and a leg must not have to predict which
 * census it needs before it runs.
 */
public final class Lane3FrameTargetCensus {

    private static long mainDraws;
    private static long sideDraws;
    private static long heldMainDraws;
    private static long mainImageUnknown;
    private static long lastMainColorImage;
    private static long mainColorSwitches;
    private static long presents;
    private static long presentsBorrowed;
    private static long presentsComposed;
    private static long lastPresentedImage;
    private static long presentVsDrawTargetMismatch;

    private Lane3FrameTargetCensus() {
    }

    /**
     * Notes one accepted Lane 3 draw at the sink's record seat (after the pipeline
     * exists, before the direct/held split). {@code mainColorImage} is the frame
     * target's colour image for a main draw, or 0 when it could not be read.
     */
    public static void noteDraw(boolean mainTarget, long mainColorImage) {
        if (!mainTarget) {
            sideDraws++;
            return;
        }
        mainDraws++;
        if (mainColorImage == 0L) {
            mainImageUnknown++;
            return;
        }
        if (lastMainColorImage != 0L && lastMainColorImage != mainColorImage) {
            mainColorSwitches++;
        }
        lastMainColorImage = mainColorImage;
    }

    /** Notes one main-target draw diverted into the capture hold at the sink. */
    public static void noteHeldMainDraw() {
        heldMainDraws++;
    }

    /**
     * Notes one present at the present seat. {@code presentedImage} is the image
     * the present is about to serve (the borrowed swapchain image on the direct
     * path, the frame target's colour image on the composed path);
     * {@code frameTargetColorImage} is the frame target's own colour image, so the
     * mismatch count separates "present serves the target the draws wrote" from
     * every other shape.
     */
    public static void notePresent(long presentedImage, boolean borrowed, long frameTargetColorImage) {
        presents++;
        if (borrowed) {
            presentsBorrowed++;
        } else {
            presentsComposed++;
        }
        lastPresentedImage = presentedImage;
        if (lastMainColorImage != 0L && frameTargetColorImage != 0L
                && frameTargetColorImage != lastMainColorImage) {
            presentVsDrawTargetMismatch++;
        }
    }

    public static long mainDraws() {
        return mainDraws;
    }

    public static long sideDraws() {
        return sideDraws;
    }

    public static long heldMainDraws() {
        return heldMainDraws;
    }

    public static long presents() {
        return presents;
    }

    public static long presentVsDrawTargetMismatch() {
        return presentVsDrawTargetMismatch;
    }

    /** The one-line readout the {@code FACET_VERIFY} summary carries. */
    public static String summary() {
        return "lane3Target[mainDraws=" + mainDraws
                + " sideDraws=" + sideDraws
                + " heldMain=" + heldMainDraws
                + " lastMainColor=0x" + Long.toHexString(lastMainColorImage)
                + " mainColorSwitches=" + mainColorSwitches
                + " mainUnknown=" + mainImageUnknown
                + " presents=" + presents
                + " borrowed=" + presentsBorrowed
                + " composed=" + presentsComposed
                + " lastPresented=0x" + Long.toHexString(lastPresentedImage)
                + " presentVsDrawTargetMismatch=" + presentVsDrawTargetMismatch
                + "]";
    }

    /** Test-only reset: the census is process-wide, so a test that notes draws starts clean. */
    static void resetForTest() {
        mainDraws = 0;
        sideDraws = 0;
        heldMainDraws = 0;
        mainImageUnknown = 0;
        lastMainColorImage = 0;
        mainColorSwitches = 0;
        presents = 0;
        presentsBorrowed = 0;
        presentsComposed = 0;
        lastPresentedImage = 0;
        presentVsDrawTargetMismatch = 0;
    }
}

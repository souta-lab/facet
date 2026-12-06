package org.soutalab.facet.vulkan;

/**
 * The fate of one native draw the Vulkan backend refused, decided as a pure function of the refusal's
 * facts (drawpath audit DP-02/DP-03, issue #425; extracted for issue #451 so the contract that used to
 * be pinned by source-order grep over {@code FacetNativeDraw.vertexBuffer} is executed instead).
 * <p>
 * The order is the contract:
 * <ol>
 * <li>The stall latch decides first. A stalled backend's draws are skipped whatever else is true -
 * there is no live frame to borrow for the excursion, and the renderer is rebuilt by the reload path,
 * not by a draw call.</li>
 * <li>The custom-program shutter's exit (DP-02, Fix B) comes next, provenance-scoped by ruling
 * #19233: only the program owner's own buffer ({@link DrawProvenance#MOD}), only with a frame
 * recording open to borrow, leaves through the excursion - the caller lets the vanilla body run and
 * the Lane 3 converter draws the geometry with the bound program.</li>
 * <li>Every other refusal - a live backend's plain refusal, and a mod-provenance shutter refusal with
 * no frame open - degrades to the counted skip: the batch is missing from the picture and no refusal
 * ever throws into the entry's uncaught callers.</li>
 * </ol>
 */
public final class NativeDrawRefusal {

    /** What the draw entry does with a refused native draw. */
    public enum Outcome {
        /** Stall latch up: counted stalled skip, the draw is handled (entry returns true). */
        STALLED_SKIP,
        /** Shutter refusal of the owner's own buffer with a frame open: the Lane 3 excursion takes it (entry returns false). */
        EXCURSION,
        /** Any other refusal: counted refused skip, the draw is handled (entry returns true). */
        REFUSED_SKIP
    }

    private NativeDrawRefusal() {
    }

    /**
     * Decides a refusal's fate from its facts.
     *
     * @param gpuStalled           the backend's stall latch is up
     * @param customProgramRefusal the refusal was the custom-program shutter's
     * @param provenance           who the refused buffer belongs to
     * @param frameBound           a frame recording is open ({@code DirectGlFrameBridge.bound()})
     */
    public static Outcome decide(boolean gpuStalled, boolean customProgramRefusal,
                                 DrawProvenance provenance, boolean frameBound) {
        if (gpuStalled) {
            return Outcome.STALLED_SKIP;
        }
        if (customProgramRefusal && provenance == DrawProvenance.MOD && frameBound) {
            return Outcome.EXCURSION;
        }
        return Outcome.REFUSED_SKIP;
    }
}

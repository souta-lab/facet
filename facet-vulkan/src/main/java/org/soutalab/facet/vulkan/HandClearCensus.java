package org.soutalab.facet.vulkan;

/** Per-recorder first-person clear diagnostics, independent of queue and render-pass ownership. */
final class HandClearCensus {
    /** Clears of any mask issued inside the renderHand bracket. */
    private long handClearsSeen;
    /** Hand-bracket clears carried by the queue (including the duplicate-issue reservation hit). */
    private long handClearsCarried;
    private long handClearsCarriedDup;
    /** Hand-bracket clears not carried: they fall to the pending latch at the next pass begin. */
    private long handClearsLatch;
    /** Hand-bracket clears not carried and ordered by a window of their own. */
    private long handClearsOrderingFlush;
    /** Hand-bracket clears not carried and deferred onto the next main group (item 29 (a)). */
    private long handClearsDeferred;
    /** Hand-bracket clears refused because a window was being recorded. */
    private long handClearsBusy;
    /** Hand-bracket clears naming neither colour nor depth. */
    private long handClearsNoOwnedAttachment;
    /** Refusal reasons among the not-carried hand-bracket clears. */
    private long handClearsRefusedNoGroup;
    private long handClearsRefusedForeign;
    private long handClearsRefusedOther;
    /** Individual {@code FACET_HAND_CLEAR} lines already printed; the census is the unbounded record. */
    private long handClearPrints;

    /** How many individual {@code FACET_HAND_CLEAR} lines print before only the census remains. */
    private static final int HAND_CLEAR_PRINT_LIMIT = 32;

    /** Records one hand-bracket clear's route, printing the first few individually. */
    void record(int mask, String route, String refusalReason, java.util.function.BooleanSupplier depthWrites) {
        this.handClearsSeen++;
        switch (route) {
            case "carried" -> this.handClearsCarried++;
            case "carried-dup" -> {
                this.handClearsCarried++;
                this.handClearsCarriedDup++;
            }
            case "latch" -> this.handClearsLatch++;
            case "ordering-flush" -> this.handClearsOrderingFlush++;
            case "deferred" -> this.handClearsDeferred++;
            case "busy" -> this.handClearsBusy++;
            case "no-owned-attachment" -> this.handClearsNoOwnedAttachment++;
            default -> {
                return;
            }
        }
        if ("latch".equals(route) || "ordering-flush".equals(route) || "deferred".equals(route)) {
            switch (refusalReason) {
                case "noGroup" -> this.handClearsRefusedNoGroup++;
                case "foreign" -> this.handClearsRefusedForeign++;
                case "none" -> {
                }
                default -> this.handClearsRefusedOther++;
            }
        }
        if (this.handClearPrints < HAND_CLEAR_PRINT_LIMIT) {
            this.handClearPrints++;
            System.out.println("[Facet] FACET_HAND_CLEAR rawMask=0x"
                    + Integer.toHexString(mask)
                    + " effectiveMask=0x" + Integer.toHexString(FramebufferClearState.effectiveClearMask(mask))
                    + " drawIsMain=" + FramebufferBindings.current().drawIsMain()
                    + " drawFbo=" + FramebufferBindings.current().drawFramebuffer()
                    + " depthWrite=" + depthWrites.getAsBoolean()
                    + " depth=" + FramebufferClearState.current().depth()
                    + " route=" + route + " refusal=" + refusalReason);
        }
    }

    /** {@return the hand-bracket clear census, so a leg separates the hand clear's seat}. */
    String summary() {
        return "seen=" + this.handClearsSeen
                + " carried=" + this.handClearsCarried
                + " carriedDup=" + this.handClearsCarriedDup
                + " latch=" + this.handClearsLatch
                + " orderingFlush=" + this.handClearsOrderingFlush
                + " deferred=" + this.handClearsDeferred
                + " busy=" + this.handClearsBusy
                + " noOwned=" + this.handClearsNoOwnedAttachment
                + " refusedNoGroup=" + this.handClearsRefusedNoGroup
                + " refusedForeign=" + this.handClearsRefusedForeign
                + " refusedOther=" + this.handClearsRefusedOther;
    }
}

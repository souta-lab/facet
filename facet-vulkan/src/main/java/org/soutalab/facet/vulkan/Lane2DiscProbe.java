package org.soutalab.facet.vulkan;

import org.soutalab.facet.core.FacetDebugFlags;

/**
 * #1877 discrimination probe (default OFF, token facet.vulkan.lane2Disc).
 * K1 replay early-return reasons, K2 group discards, K3 producer/frame slot
 * mismatch, K4 frame signature (group counts + present path). Periodic dump
 * line FACET_LANE2_DISC every 300 counted events/frames.
 */
final class Lane2DiscProbe {
    static final boolean ENABLED = FacetDebugFlags.probeBool("facet.vulkan.lane2Disc");
    // K1 reasons
    static long replayStalled, replayNoHudTarget, replayEmptyGroups, replayNoGlless, replayOk;
    static long replayLastFrame = -1L;
    // K2
    static long discardCalls, discardGroups;
    // K3
    static long slotMismatch, slotChecks, slotLastProducer = -1L, slotLastFrame = -1L;
    // K4
    static long sigFrames, sigEmptyLane2, sigLastGroups = -1L;
    static long presentDeferred, presentBorrow, presentInline, presentSkip;
    private static long dumpCounter;

    private Lane2DiscProbe() {}

    static void noteReplayReturn(int reason, long frameId, int groups) {
        if (!ENABLED) return;
        switch (reason) {
            case 0 -> replayStalled++;
            case 1 -> replayNoHudTarget++;
            case 2 -> replayEmptyGroups++;
            case 3 -> replayNoGlless++;
            default -> replayOk++;
        }
        replayLastFrame = frameId;
        sigLastGroups = groups;
        maybeDump();
    }

    static void noteDiscard(int groups) {
        if (!ENABLED) return;
        discardCalls++;
        discardGroups += Math.max(0, groups);
        maybeDump();
    }

    static void noteSlotCheck(int producerSlot, int frameSlot) {
        if (!ENABLED) return;
        slotChecks++;
        if (producerSlot != frameSlot) {
            slotMismatch++;
            slotLastProducer = producerSlot;
            slotLastFrame = frameSlot;
        }
        maybeDump();
    }

    static void notePresent(int path) {
        if (!ENABLED) return;
        switch (path) {
            case 0 -> presentDeferred++;
            case 1 -> presentBorrow++;
            case 2 -> presentInline++;
            default -> presentSkip++;
        }
        maybeDump();
    }

    static void noteSignature(int lane2Groups) {
        if (!ENABLED) return;
        sigFrames++;
        if (lane2Groups == 0) sigEmptyLane2++;
        sigLastGroups = lane2Groups;
    }

    private static void maybeDump() {
        if (++dumpCounter % 300L != 0L) return;
        System.out.println("FACET_LANE2_DISC k1 stalled=" + replayStalled
            + " noHudTarget=" + replayNoHudTarget + " emptyGroups=" + replayEmptyGroups
            + " noGlless=" + replayNoGlless + " ok=" + replayOk + " lastFrame=" + replayLastFrame
            + " k2 discardCalls=" + discardCalls + " discardGroups=" + discardGroups
            + " k3 slotChecks=" + slotChecks + " slotMismatch=" + slotMismatch
            + " lastProducer=" + slotLastProducer + " lastFrameSlot=" + slotLastFrame
            + " k4 sigFrames=" + sigFrames + " sigEmptyLane2=" + sigEmptyLane2
            + " present deferred=" + presentDeferred + " borrow=" + presentBorrow
            + " inline=" + presentInline + " skip=" + presentSkip);
    }

    static void dumpFinal() {
        if (!ENABLED) return;
        dumpCounter = 299L;
        maybeDump();
    }
}

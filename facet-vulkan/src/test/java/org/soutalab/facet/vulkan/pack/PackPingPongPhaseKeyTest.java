package org.soutalab.facet.vulkan.pack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;

/**
 * The H3 cap revision's phase key (H3CAP-NEON-RULING-2026-12-09):
 * {@code PingPongState.maskedStateHash} over a program's read selection.
 * For selections within the low word (at most 64 ping-pong targets, every
 * real pack) the key IS the masked parity pattern - lossless, so two
 * distinct realised phases of one seat never collide. Past 64 targets the
 * key spills into the same 64-bit masked hash the U-2 stamp uses. This
 * replaces the old {@code phaseOf} packing, whose {@code int} result
 * silently wrapped its shifts for selections past 32 targets.
 */
class PackPingPongPhaseKeyTest {

    @Test
    void keyIsTheMaskedParityPatternWithinTheLowWord() {
        PackAttachments.PingPongState state = new PackAttachments.PingPongState();
        int a = state.register();
        int b = state.register();
        int c = state.register();
        long wantedLow = (1L << a) | (1L << b) | (1L << c);
        assertEquals(0L, state.maskedStateHash(wantedLow, null));
        state.toggle(b);
        assertEquals(1L << b, state.maskedStateHash(wantedLow, null),
                "the key carries exactly the selected targets' parities");
        state.toggle(a);
        state.toggle(c);
        assertEquals(wantedLow, state.maskedStateHash(wantedLow, null));
        state.toggle(b);
        assertEquals((1L << a) | (1L << c), state.maskedStateHash(wantedLow, null),
                "a second toggle returns the target to its first side");
    }

    @Test
    void keyIgnoresUnselectedTargets() {
        PackAttachments.PingPongState state = new PackAttachments.PingPongState();
        int a = state.register();
        int other = state.register();
        state.toggle(other);
        assertEquals(0L, state.maskedStateHash(1L << a, null),
                "flips of targets outside the selection never move the key");
    }

    @Test
    void keyDistinguishesEveryRealisedPhaseOfAWideSelection() {
        // k = 40 targets: the old int phase packing wrapped at k > 32.
        PackAttachments.PingPongState state = new PackAttachments.PingPongState();
        int[] bits = new int[40];
        long wantedLow = 0L;
        for (int i = 0; i < bits.length; i++) {
            bits[i] = state.register();
            wantedLow |= 1L << bits[i];
        }
        long base = state.maskedStateHash(wantedLow, null);
        for (int j = 0; j < bits.length; j++) {
            state.toggle(bits[j]);
            assertNotEquals(base, state.maskedStateHash(wantedLow, null),
                    "flipping target " + j + " must move the key");
            assertEquals(base ^ (1L << bits[j]), state.maskedStateHash(wantedLow, null),
                    "the moved bit is exactly the flipped target's");
            state.toggle(bits[j]);
        }
    }

    @Test
    void keySpillsPast64Targets() {
        PackAttachments.PingPongState state = new PackAttachments.PingPongState();
        int last = -1;
        for (int i = 0; i < 70; i++) {
            last = state.register();
        }
        assertEquals(69, last);
        long wantedLow = 1L;
        long[] wantedExtra = {1L << (last - 64)};
        long base = state.maskedStateHash(wantedLow, wantedExtra);
        state.toggle(last);
        assertNotEquals(base, state.maskedStateHash(wantedLow, wantedExtra),
                "a spill-word target's flip moves the hashed key");
        state.toggle(0);
        assertNotEquals(base, state.maskedStateHash(wantedLow, wantedExtra));
    }
}

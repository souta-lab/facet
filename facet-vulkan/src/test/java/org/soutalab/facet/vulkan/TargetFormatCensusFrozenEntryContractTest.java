package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.RenderTargetRegistry.TargetFormatClass;
import org.soutalab.facet.vulkan.TargetFormatCensus.Outcome;
import org.soutalab.facet.vulkan.TargetFormatCensus.Resolution;
import org.soutalab.facet.vulkan.TargetFormatCensus.Verdict;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * TargetFormatCensus froze its verdict table unguarded: an Outcome
 * with a null verdict or a null/blank reason died unnamed in
 * noteResolution()'s switches (or counted a fallback under no reason
 * bucket), and a Resolution with a null chosen/widestRequested class
 * died unnamed in decide()'s bytesPerPixel() comparison and the
 * census line, or compared unequal to everything and was counted as
 * a fallback no request made. decide() only returns a verdict with a
 * non-blank reason token, and both Resolution classes are always a
 * real class (the default when no mapped request asked), so the
 * public records now refuse the rest by name. slot0Gl's documented
 * 0 (unrecorded) and -1 (forced) sentinels stay legal.
 */
class TargetFormatCensusFrozenEntryContractTest {

    private static Resolution resolution(TargetFormatClass chosen, int slot0Gl,
            TargetFormatClass widestRequested) {
        return new Resolution(chosen, 4102, slot0Gl, widestRequested,
                false, false, false, false, false, false);
    }

    @Test
    void outcomeWithoutVerdictRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> new Outcome(null, "none"));
    }

    @Test
    void outcomeWithoutReasonRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> new Outcome(Verdict.FALLBACK, null));
        assertThrows(IllegalArgumentException.class,
                () -> new Outcome(Verdict.FALLBACK, ""));
        assertThrows(IllegalArgumentException.class,
                () -> new Outcome(Verdict.EXACT, "  "));
    }

    @Test
    void resolutionWithoutChosenClassRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> resolution(null, 0x8058, TargetFormatClass.RGBA8_UNORM));
    }

    @Test
    void resolutionWithoutWidestRequestedClassRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> resolution(TargetFormatClass.RGBA8_UNORM, 0x8058, null));
    }

    @Test
    void realVerdictsAndSentinelResolutionsStillFreeze() {
        assertEquals(new Outcome(Verdict.EXACT, "none"),
                TargetFormatCensus.decide(resolution(TargetFormatClass.RGBA8_UNORM, 0x8058,
                        TargetFormatClass.RGBA8_UNORM)));
        assertEquals(new Outcome(Verdict.FALLBACK, "unrecorded"),
                TargetFormatCensus.decide(resolution(TargetFormatClass.RGBA8_UNORM, 0,
                        TargetFormatClass.RGBA8_UNORM)));
        assertEquals(new Outcome(Verdict.EXACT, "none"),
                TargetFormatCensus.decide(resolution(TargetFormatClass.RGBA16_FLOAT, -1,
                        TargetFormatClass.RGBA16_FLOAT)));
    }
}

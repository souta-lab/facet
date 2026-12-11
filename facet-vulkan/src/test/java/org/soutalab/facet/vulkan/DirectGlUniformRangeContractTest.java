package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Guards the DirectGl sink's uniform-range check against the signed read of a uint32 limit.
 * <p>
 * {@code maxUniformBufferRange} is a uint32. RADV reports 0xFFFFFFFF for it, which a signed Java int reads
 * as -1; held that way, the sink's guard refused every packed block as oversized and every DirectGl draw on
 * an RX 6400 was refused {@code descriptor_exhausted}. Intel's 134217728 stays positive as a signed int,
 * which is why the defect only ever fired on RADV. The sink now holds the limit unsigned, the form the
 * terrain pipeline already used, and this test holds both sides of the guard: a 0xFFFFFFFF limit refuses no
 * real block, and a genuinely small limit still refuses a block past it.
 * <p>
 * This is a contract test, not evidence about rendering: the real-run acceptance is a glprobe run on the
 * RX 6400, registered separately.
 */
class DirectGlUniformRangeContractTest {

    /** The widest packed FFP block the translator can emit (declaration union bound, RADV hunt 2026-11-30). */
    private static final int WIDEST_FFP_BLOCK = 1440;
    /** A large guest block, Lux's scale (about 64 KiB). */
    private static final int LARGE_GUEST_BLOCK = 65_536;

    @Test
    void aLimitOfAllOnesRefusesNoRealBlock() {
        int radvBits = -1; // 0xFFFFFFFF, what LWJGL hands back for RADV's maxUniformBufferRange
        long range = Integer.toUnsignedLong(radvBits);
        assertEquals(4_294_967_295L, range, "the RADV limit is the full uint32 range, not -1");
        assertFalse(VulkanDirectGlSink.uniformBlockExceedsRange(1_280, range),
                "an ordinary packed FFP block passes under the RADV limit");
        assertFalse(VulkanDirectGlSink.uniformBlockExceedsRange(WIDEST_FFP_BLOCK, range),
                "even the widest possible FFP block passes under the RADV limit");
        assertFalse(VulkanDirectGlSink.uniformBlockExceedsRange(LARGE_GUEST_BLOCK, range),
                "a large guest block passes under the RADV limit");
    }

    @Test
    void aPositiveLimitBehavesAsBefore() {
        long intel = Integer.toUnsignedLong(134_217_728);
        assertFalse(VulkanDirectGlSink.uniformBlockExceedsRange(WIDEST_FFP_BLOCK, intel),
                "ordinary blocks pass under the Intel limit, as they did when the read was signed");
        assertFalse(VulkanDirectGlSink.uniformBlockExceedsRange(LARGE_GUEST_BLOCK, intel),
                "a large guest block still passes under the Intel limit");
    }

    @Test
    void aGenuinelySmallLimitStillRefuses() {
        long guaranteedMinimum = 16_384L; // the smallest maxUniformBufferRange Vulkan guarantees
        assertFalse(VulkanDirectGlSink.uniformBlockExceedsRange(16_384, guaranteedMinimum),
                "a block exactly at the limit passes");
        assertTrue(VulkanDirectGlSink.uniformBlockExceedsRange(16_385, guaranteedMinimum),
                "a block one byte past a genuinely small limit is still refused");
        assertTrue(VulkanDirectGlSink.uniformBlockExceedsRange(1_280, 1_024L),
                "an ordinary block is refused by a limit below its size");
    }

    /**
     * The wiring, executed (issue #451 conversion; was a source-string pin): the limit field is a
     * long - wide enough for the unsigned uint32, so the signed int field cannot return - and the
     * refusal exception carries the reason string the census names the seat by. The two call
     * seats (the unsigned read of maxUniformBufferRange and the snapshot guard going through
     * uniformBlockExceedsRange) need a live device to execute; they are structural and are
     * documented here rather than pinned by source text, per AGENTS.md.
     */
    @Test
    void theSinkHoldsTheLimitUnsignedAndRefusesByName() throws Exception {
        assertEquals(long.class,
                VulkanDirectGlSink.class.getDeclaredField("maxUniformRange").getType(),
                "the limit is held in a long, wide enough for the unsigned uint32");
        Class<?> refusal = Class.forName(
                "org.soutalab.facet.vulkan.VulkanDirectGlSink$UniformRangeExceededException");
        java.lang.reflect.Constructor<?> ctor = refusal.getDeclaredConstructor();
        ctor.setAccessible(true);
        Throwable thrown = (Throwable) ctor.newInstance();
        assertEquals("uniform block exceeds maxUniformBufferRange", thrown.getMessage(),
                "the refusal keeps its reason string, so the census still names the seat");
        assertEquals(org.soutalab.facet.glcompat.backend.DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE,
                VulkanDirectGlSink.descriptorStageReason((Throwable) thrown),
                "an oversized uniform block is the program-vs-device bucket, not descriptor exhaustion");
    }
}

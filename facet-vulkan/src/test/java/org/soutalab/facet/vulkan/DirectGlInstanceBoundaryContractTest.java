package org.soutalab.facet.vulkan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The instance-boundary contract after fp2 rerun #11 (jar = main f6cc1918d)
 * re-read bundle K under real routed traffic and failed it: 76 VUID lines.
 * Bundle K's coalescing held the sink's main instance open across entrances
 * on the premise that the stage machinery never records while one is open;
 * the premise missed the other direction. The machinery's pass begins DO
 * record into the same unified buffer between converter entrances - a
 * terrain layer pass, a Lane 2 window, the coordinator's pack recording -
 * and each begins with {@code GllessFrameTarget.recordAcquireBarriers},
 * whose steady-state memory barrier (and the render-pass begin right after
 * it) landed inside the held instance: VUID 09553 with the 09556 / 09586
 * stage-mask family, in both the 1.x form (the frame target's barrier) and
 * the Barrier2 form (the sink's own guest memory barrier, the one barrier
 * entrance the coalescing census missed - it arrived with the compute
 * bundle and no guest call reached it until the surface routing landed).
 *
 * <p>The contract pinned here, in the idiom of
 * {@link DirectGlMainTargetBracketContractTest}: (1) the sink's guest
 * memory barrier is a close-first entrance like every other non-main
 * entrance; (2) every pass begin's acquire closes the converter's held
 * instance before its first barrier records, through the frame bridge's
 * converter seat; (3) the sink the funnel constructs is the sink registered
 * at that seat. What this does not prove: that a real device accepts the
 * resulting stream - that is the fp2 rerun's evidence, not a unit test's.
 * <p>
 * The entrance-order pins are structural (recording order inside a live
 * instance needs a device, so it is a code-shape contract per AGENTS.md);
 * the bridge registration, the null seats, and the held-state drop are
 * executed directly in this class.
 */
class DirectGlInstanceBoundaryContractTest {

    private static final String SINK_SOURCE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDirectGlSink.java";

    private static final String TARGET_SOURCE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GllessFrameTarget.java";

    private static final String BRIDGE_SOURCE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/DirectGlFrameBridge.java";

    private static final String FUNNEL_SOURCE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java";

    @AfterEach
    void unregisterAfter() {
        DirectGlFrameBridge.registerConverterSink(null);
        DirectGlFrameBridge.unbindFrame();
    }

    @Test
    void theGuestMemoryBarrierClosesTheHeldInstanceBeforeRecording() throws IOException {
        String body = methodBody(read(SINK_SOURCE), "public void memoryBarrier(",
                "// -- the coalesced main bracket");
        int close = body.indexOf("closeOpenMainRendering(cmd)");
        int record = body.indexOf("VK13.vkCmdPipelineBarrier2(cmd");
        assertTrue(close >= 0 && close < record,
                "the guest memory barrier closes the held main instance before its"
                        + " barrier records - a barrier inside the instance is the"
                        + " Barrier2 form of the 09553 family");
    }

    @Test
    void everyPassBeginAcquireClosesTheConverterInstanceBeforeItsBarriers() throws IOException {
        String body = methodBody(read(TARGET_SOURCE),
                "public void recordAcquireBarriers(VkCommandBuffer commandBuffer, boolean frameImageAttached)",
                "public boolean frameImageAcquireNeeded()");
        int close = body.indexOf("DirectGlFrameBridge.closeConverterRendering(commandBuffer)");
        int barriers = body.indexOf("recordLayoutBarriers(commandBuffer, false)");
        assertTrue(close >= 0 && close < barriers,
                "the acquire every pass begin enters through closes the converter's"
                        + " held instance before its first barrier records");
    }

    @Test
    void theBridgeCloseReachesTheRegisteredSink() throws IOException {
        String bridge = read(BRIDGE_SOURCE);
        String close = methodBody(bridge, "public static void closeConverterRendering(",
                "\n    }");
        assertTrue(close.contains("sink.closeHeldMainRendering(buffer)"),
                "the bridge's close delegates to the registered sink");
        String sink = read(SINK_SOURCE);
        String held = methodBody(sink, "public void closeHeldMainRendering(", "\n    }");
        assertTrue(held.contains("closeOpenMainRendering(cmd)"),
                "the sink's foreign-boundary close is the other-kind entrances' own end");
        assertTrue(read(FUNNEL_SOURCE).contains(
                        "DirectGlFrameBridge.registerConverterSink(funnel.directGlSink)"),
                "the funnel registers the sink it constructs and installs");
    }

    @Test
    void theBridgeCloseIsSilentWhenNothingIsHeld() throws Exception {
        // No sink registered: the close is a no-op, so a frame recorded
        // without a converter (or before its funnel exists) is untouched.
        DirectGlFrameBridge.registerConverterSink(null);
        DirectGlFrameBridge.closeConverterRendering(dummyCommandBuffer());

        // A registered sink holding no instance: its close records nothing -
        // had it recorded, the call would have faulted on the address-only
        // buffer instead of returning.
        var constructor = VulkanContext.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        VulkanContext context = constructor.newInstance();
        DirectGlFrameBridge.registerConverterSink(new VulkanDirectGlSink(context, null, null));
        DirectGlFrameBridge.closeConverterRendering(dummyCommandBuffer());
    }

    @Test
    void theBridgeCloseReachesOnlyTheCurrentlyRegisteredSink() throws Exception {
        VkCommandBuffer buffer = dummyCommandBuffer();
        VulkanDirectGlSink first = newSink();
        VulkanDirectGlSink second = newSink();
        setHeld(first, buffer);
        setHeld(second, buffer);
        // Registration replaces: closing through the bridge drops the second
        // sink's held state and leaves the first sink's untouched. The held
        // target is null in both, so no native end records on the dummy.
        DirectGlFrameBridge.registerConverterSink(first);
        DirectGlFrameBridge.registerConverterSink(second);
        DirectGlFrameBridge.closeConverterRendering(buffer);
        assertNull(held(second), "the registered sink's held state is dropped");
        assertSame(buffer, held(first), "a replaced sink is no longer reached by the bridge");
        // Re-registering the first sink makes it reachable again.
        DirectGlFrameBridge.registerConverterSink(first);
        DirectGlFrameBridge.closeConverterRendering(buffer);
        assertNull(held(first), "the re-registered sink's held state is dropped");
    }

    @Test
    void nullSeatsAndForeignBuffersDropHeldStateSilently() throws Exception {
        VkCommandBuffer buffer = dummyCommandBuffer();
        VkCommandBuffer foreign = dummyCommandBuffer();
        VulkanDirectGlSink sink = newSink();
        DirectGlFrameBridge.registerConverterSink(sink);
        // A null buffer never reaches the sink: held state survives.
        setHeld(sink, buffer);
        DirectGlFrameBridge.closeConverterRendering(null);
        assertSame(buffer, held(sink), "a null buffer close is a no-op");
        // A foreign buffer drops the held state without recording an end
        // into a recording that never opened the instance.
        DirectGlFrameBridge.closeConverterRendering(foreign);
        assertNull(held(sink), "a foreign buffer drops the held state silently");
        // The sink's own null seat is equally silent, held state included:
        // closeHeldMainRendering(null) flushes pending compute only.
        setHeld(sink, buffer);
        sink.closeHeldMainRendering(null);
        assertSame(buffer, held(sink), "the sink's null close leaves held state alone");
        // Unregistering restores the no-sink silence, invalidate included.
        DirectGlFrameBridge.registerConverterSink(null);
        DirectGlFrameBridge.closeConverterRendering(buffer);
        DirectGlFrameBridge.invalidateConverterDynamicState();
        assertSame(buffer, held(sink), "no registered sink means no close reaches it");
    }

    private static VulkanDirectGlSink newSink() throws Exception {
        var constructor = VulkanContext.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        return new VulkanDirectGlSink(constructor.newInstance(), null, null);
    }

    private static void setHeld(VulkanDirectGlSink sink, VkCommandBuffer buffer) throws Exception {
        var field = VulkanDirectGlSink.class.getDeclaredField("openMainCmd");
        field.setAccessible(true);
        field.set(sink, buffer);
    }

    private static Object held(VulkanDirectGlSink sink) throws Exception {
        var field = VulkanDirectGlSink.class.getDeclaredField("openMainCmd");
        field.setAccessible(true);
        return field.get(sink);
    }

    // -- helpers ----------------------------------------------------------------

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
    }

    /** The slice of {@code source} from the method's declaration to the next member's. */
    private static String methodBody(String source, String declaration, String nextMember) {
        int start = source.indexOf(declaration);
        assertTrue(start >= 0, "declaration present: " + declaration);
        int end = source.indexOf(nextMember, start);
        assertTrue(end > start, "next member present after " + declaration + ": " + nextMember);
        return source.substring(start, end);
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }

    private static VkCommandBuffer dummyCommandBuffer() throws Exception {
        // The idiom of DirectGlFrameGateContractTest: a device allocated without its
        // constructor, so the buffer's constructor only stores the reference and nothing on
        // the paths asserted here ever calls natively on it.
        VkDevice device = TestInstances.allocate(VkDevice.class);
        return new VkCommandBuffer(1L, device);
    }
}

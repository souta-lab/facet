package org.soutalab.facet.vulkan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for Lane 3 consumption of Lane 2's deferred depth-only main clear (item 29 (a)):
 * when {@code EntityRenderer.renderWorldPass} issues {@code GlStateManager.clear(GL_DEPTH_BUFFER_BIT)}
 * ahead of {@code renderHand} while the Lane 2 queue is empty, {@link Lane2ImmediateRecorder}
 * defers the clear into {@code deferredMainPreClear}. If the first hand draw lands in Lane 3
 * (e.g. Flan's Mod 3D guns via {@link VulkanDirectGlSink}), {@link VulkanDirectGlSink#ensureMainRendering}
 * must consume and apply that deferred depth clear inside the main rendering pass before the
 * Lane 3 draw executes; otherwise the draw tests against the uncleared world depth buffer.
 * <p>
 * Conversion (#451): the bridge consumer seat is executed directly (registration,
 * replacement, null withdrawal, exact depth values, unbind); the sink's native
 * vkCmdClearAttachments recording and coordinator wiring, which need a live device/frame,
 * remain documented structural pins.
 */
class Lane3DeferredDepthClearContractTest {

    private static final String SINK_SOURCE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDirectGlSink.java";
    private static final String COORDINATOR_SOURCE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java";
    private static final String RECORDER_SOURCE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";

    @BeforeEach
    void resetBefore() {
        DirectGlFrameBridge.unbindFrame();
    }

    @AfterEach
    void resetAfter() {
        DirectGlFrameBridge.unbindFrame();
    }

    @Test
    void bridgeReturnsNaNWhenUnregisteredAndConsumesOnceWhenRegistered() {
        assertTrue(Double.isNaN(DirectGlFrameBridge.consumeDeferredMainDepthClear()),
                "unregistered bridge must report no deferred depth clear");

        AtomicBoolean pending = new AtomicBoolean(true);
        DirectGlFrameBridge.registerDeferredMainDepthClearConsumer(
                () -> pending.compareAndSet(true, false) ? 1.0D : Double.NaN);

        assertEquals(1.0D, DirectGlFrameBridge.consumeDeferredMainDepthClear(), 0.0D,
                "first consume must return the deferred clear depth");
        assertTrue(Double.isNaN(DirectGlFrameBridge.consumeDeferredMainDepthClear()),
                "second consume must see the deferred clear already spent");

        DirectGlFrameBridge.unbindFrame();
        pending.set(true);
        assertTrue(Double.isNaN(DirectGlFrameBridge.consumeDeferredMainDepthClear()),
                "unbindFrame must clear the registered consumer");
    }

    @Test
    void bridgeReplacementNullWithdrawalAndExactDepths() {
        assertEquals(0L, DirectGlFrameBridge.frameGeneration(), "unbound frame has no generation");

        DirectGlFrameBridge.registerDeferredMainDepthClearConsumer(() -> 0.25D);
        assertEquals(0.25D, DirectGlFrameBridge.consumeDeferredMainDepthClear(), 0.0D,
                "the registered consumer's exact depth is returned");

        DirectGlFrameBridge.registerDeferredMainDepthClearConsumer(() -> 0.75D);
        assertEquals(0.75D, DirectGlFrameBridge.consumeDeferredMainDepthClear(), 0.0D,
                "a later registration replaces the earlier consumer");

        DirectGlFrameBridge.registerDeferredMainDepthClearConsumer(null);
        assertTrue(Double.isNaN(DirectGlFrameBridge.consumeDeferredMainDepthClear()),
                "registering null withdraws the consumer");

        DirectGlFrameBridge.registerDeferredMainDepthClearConsumer(() -> 0.0D);
        assertEquals(0.0D, DirectGlFrameBridge.consumeDeferredMainDepthClear(), 0.0D,
                "a zero depth clear is a real clear, not absence");
        DirectGlFrameBridge.unbindFrame();
        assertTrue(Double.isNaN(DirectGlFrameBridge.consumeDeferredMainDepthClear()));
    }

    @Test
    void sinkEnsureMainRenderingAppliesDeferredDepthClearOnBothOpenAndJoinPaths() throws IOException {
        String source = Files.readString(findRepoFile(SINK_SOURCE));
        int start = source.indexOf("private void ensureMainRendering(");
        assertTrue(start >= 0, "ensureMainRendering must exist");
        int end = source.indexOf("\n    }", start);
        assertTrue(end > start, "ensureMainRendering must have a closing brace");
        String ensure = source.substring(start, end);

        int first = ensure.indexOf("applyDeferredMainDepthClearIfAny(cmd, stack, main)");
        assertTrue(first >= 0, "join branch must apply deferred main depth clear");
        int second = ensure.indexOf("applyDeferredMainDepthClearIfAny(cmd, stack, main)", first + 1);
        assertTrue(second > first, "reopen branch must also apply deferred main depth clear");

        int helperStart = source.indexOf("private void applyDeferredMainDepthClearIfAny(");
        assertTrue(helperStart > end, "helper must follow ensureMainRendering");
        int helperEnd = source.indexOf("\n    }", helperStart);
        String helper = source.substring(helperStart, helperEnd);
        assertTrue(helper.contains("main.depthAttachment() == null"),
                "helper must guard against depthless main targets");
        assertTrue(helper.contains("DirectGlFrameBridge.consumeDeferredMainDepthClear()"),
                "helper must consume through DirectGlFrameBridge");
        assertTrue(helper.contains("VK10.VK_IMAGE_ASPECT_DEPTH_BIT")
                        && helper.contains("VK10.vkCmdClearAttachments(cmd, attachments, rectangles)"),
                "helper must issue a native depth-only vkCmdClearAttachments");
    }

    @Test
    void coordinatorWiresRecorderConsumerAtFramePublication() throws IOException {
        String coordinator = Files.readString(findRepoFile(COORDINATOR_SOURCE));
        assertTrue(coordinator.contains("DirectGlFrameBridge.registerDeferredMainDepthClearConsumer("),
                "FrameCoordinator must register the deferred depth-clear consumer when binding the frame");
        assertTrue(coordinator.contains("this.funnel::facet$consumeDeferredMainDepthClearForDirectGl"),
                "FrameCoordinator must bind Lane2ImmediateRecorder's consumer method");

        String recorder = Files.readString(findRepoFile(RECORDER_SOURCE));
        assertTrue(recorder.contains("double facet$consumeDeferredMainDepthClearForDirectGl()"),
                "Lane2ImmediateRecorder must expose the DirectGl deferred-clear consumer");
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("Cannot locate " + repoRelative);
    }
}

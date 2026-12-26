package org.soutalab.facet.vulkan;

import java.util.function.DoubleSupplier;
import java.util.function.IntPredicate;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.soutalab.facet.core.frame.ActiveRenderTargets;

/**
 * The frame seat the Lane 3 sink records into: while a frame's unified command buffer is open and
 * its main rendering is active, the frame owner publishes the buffer and the main (swapchain,
 * registry id 0) targets here, and the {@link VulkanDirectGlSink} records converter draws into
 * that same buffer - the "same FrameCoordinator" the plan's interface-3 contract (clause 3)
 * requires, so a mod's direct-GL draw lands inside the frame it was issued in, ordered with
 * everything else the frame records.
 * <p>
 * Ownership: exactly one writer (the frame owner, today the terrain backend's frame begin/finish;
 * the fixed four-stage core takes the seat over at S3-b), any number of readers on the render
 * thread. When nothing is bound, sink draws are counted and dropped by the sink - never recorded
 * into a stale buffer.
 */
public final class DirectGlFrameBridge {

    /**
     * Images of the active main rendering. Color is slot zero. Both images are single-sampled and
     * support transfer source and destination usage. The layouts must match the owner's rendering.
     * The owner stores attachments when rendering ends so the sink can resume with LOAD.
     */
    public record MainImages(long colorImage, int colorLayout, long depthImage, int depthLayout,
                             boolean stencilAttached) {
    }

    private record Frame(VkCommandBuffer commandBuffer, ActiveRenderTargets targets, MainImages images,
                         long generation) {
    }

    /**
     * The HUD cache's back face, standing in for the main target while a rebuild captures.
     *
     * @param needsClear whether this is the rebuild's first use of the face, so its old picture must go
     */
    record HudCapture(ActiveRenderTargets targets, MainImages images, boolean needsClear) {
    }

    /**
     * The HUD cache's side of a main-target draw. While a rebuild captures, whatever the HUD draws on the
     * main target belongs in the cache; a draw that lands on the frame itself is on screen for the rebuild
     * frame only and missing from every frame the cache serves until the next one.
     */
    interface HudCaptureSource {
        /** Whether main-target drawing is being captured now. */
        boolean active();

        /**
         * Moves the face into its attachment layouts in {@code buffer}, outside any rendering instance.
         *
         * @return the face to draw into, or {@code null} when none fits {@code main} and the frame keeps the draw
         */
        HudCapture open(VkCommandBuffer buffer, MemoryStack stack, ActiveRenderTargets main);
    }

    private static volatile Frame frame;
    private static long nextGeneration = 1L;

    private static volatile VulkanDirectGlSink converterSink;
    private static volatile DoubleSupplier deferredMainDepthClearConsumer;
    private static volatile IntPredicate framebufferColorTexturePublisher;
    private static volatile HudCaptureSource hudCaptureSource;

    private DirectGlFrameBridge() {
    }

    /** Publishes the open frame for drawing and in-place clears. */
    public static void bindFrame(VkCommandBuffer buffer, ActiveRenderTargets targets) {
        bindFrame(buffer, targets, null);
    }

    /** Publishes the open frame and the images needed for transfers. */
    public static void bindFrame(VkCommandBuffer buffer, ActiveRenderTargets targets, MainImages images) {
        frame = new Frame(buffer, targets, images, nextGeneration++);
    }

    /** Rebinds the open frame to a new active primary command buffer after a mid-frame splice. */
    public static void rebindCommandBuffer(VkCommandBuffer buffer) {
        Frame current = frame;
        if (current != null && buffer != null) {
            frame = new Frame(buffer, current.targets(), current.images(), nextGeneration++);
        }
    }

    /** Monotonic identifier of the currently bound frame recording, or 0 when unbound. */
    static long frameGeneration() {
        Frame current = frame;
        return current == null ? 0L : current.generation();
    }

    /** Withdraws the frame at its boundary. */
    public static void unbindFrame() {
        frame = null;
        deferredMainDepthClearConsumer = null;
        framebufferColorTexturePublisher = null;
        hudCaptureSource = null;
    }

    /** Registers the Lane 2 recorder's HUD cache capture for the open frame. */
    static void registerHudCaptureSource(HudCaptureSource source) {
        hudCaptureSource = source;
    }

    /** {@return whether main-target drawing belongs in the HUD cache now}. */
    static boolean hudCaptureActive() {
        HudCaptureSource source = hudCaptureSource;
        return source != null && source.active();
    }

    /** Opens the HUD cache's face for main-target drawing, or answers {@code null} when the frame keeps it. */
    static HudCapture openHudCapture(VkCommandBuffer buffer, MemoryStack stack, ActiveRenderTargets main) {
        HudCaptureSource source = hudCaptureSource;
        return source == null || !source.active() ? null : source.open(buffer, stack, main);
    }

    /**
     * Registers the Lane 2 recorder's deferred depth-clear consumer for the open frame
     * (item 29 (a)): when a depth-only main clear (such as {@code EntityRenderer.renderWorldPass}'s
     * clear before {@code renderHand}) is deferred while the Lane 2 queue is empty and the next
     * draw lands in Lane 3 (e.g. Flan's Mod 3D guns), {@link VulkanDirectGlSink} consumes and
     * applies that clear inside its main rendering pass ahead of the Lane 3 draw.
     */
    public static void registerDeferredMainDepthClearConsumer(DoubleSupplier consumer) {
        deferredMainDepthClearConsumer = consumer;
    }

    /**
     * Consumes a pending deferred main depth clear from the active Lane 2 recorder, if any.
     *
     * @return the GL clear depth to record, or {@link Double#NaN} when none is pending
     */
    static double consumeDeferredMainDepthClear() {
        DoubleSupplier consumer = deferredMainDepthClearConsumer;
        return consumer == null ? Double.NaN : consumer.getAsDouble();
    }

    /** Registers the Lane 2 recorder's framebuffer colour-texture publisher for the open frame (#1560). */
    public static void registerFramebufferColorTexturePublisher(IntPredicate publisher) {
        framebufferColorTexturePublisher = publisher;
    }

    static boolean hasFramebufferColorTexturePublisher() {
        return framebufferColorTexturePublisher != null;
    }

    /** Publishes a game/mod framebuffer's colour texture into the registry so DirectGL can attach or sample it. */
    static boolean publishFramebufferColorTexture(int glTextureId) {
        IntPredicate publisher = framebufferColorTexturePublisher;
        return publisher != null && publisher.test(glTextureId);
    }

    /** Registers the converter sink whose held instance foreign recordings must close. */
    public static void registerConverterSink(VulkanDirectGlSink sink) {
        converterSink = sink;
    }

    /**
     * Ends any main rendering instance the converter holds open in
     * {@code buffer}, ahead of a frame-machinery recording (a pass begin and
     * the barriers that precede it). A barrier or a render-pass begin
     * recorded inside the converter's dynamic rendering instance is invalid
     * - the fp2 rerun #11 VUID 09553 / 09556 / 09586 family - and the
     * converter cannot see this boundary from its own entrances: its draws
     * arrive in game phases, while the machinery's passes record between
     * them into the same buffer.
     */
    public static void closeConverterRendering(VkCommandBuffer buffer) {
        VulkanDirectGlSink sink = converterSink;
        if (sink != null && buffer != null) {
            sink.closeHeldMainRendering(buffer);
        }
    }

    /**
     * K-7: the recording-begin companion to {@link #closeConverterRendering}. The
     * frame owner calls this immediately after it begins a new recording of the
     * unified buffer, so the converter sink's dynamic-state ledger starts the
     * recording empty even when the buffer's address is unchanged across the reset.
     */
    public static void invalidateConverterDynamicState() {
        VulkanDirectGlSink sink = converterSink;
        if (sink != null) {
            sink.invalidateDynamicStateLedger();
        }
    }

    public static boolean bound() {
        return frame != null;
    }

    /**
     * The open frame's recording, for the caller to record into. While the full-frame worker still has queued work the
     * recording is the worker's, so this first takes it back: two threads recording into one command buffer crash the
     * driver.
     */
    public static VkCommandBuffer commandBuffer() {
        FrameCoordinator.takeRecordingFromWorkerAny();
        Frame current = frame;
        return current == null ? null : current.commandBuffer();
    }

    public static ActiveRenderTargets mainTargets() {
        Frame current = frame;
        return current == null ? null : current.targets();
    }

    public static MainImages mainImages() {
        Frame current = frame;
        return current == null ? null : current.images();
    }
}

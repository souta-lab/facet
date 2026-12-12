package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The texture copy service's refusal form and copy order (rewrite-regression audit
 * pre-0.2 items X7 and Z1e), executed against a proxy {@link TextureCopyService.Host}.
 * <p>
 * X7: the raw write path used to throw on every write to a renderer-owned image. The
 * descendant answers every request with a value - {@code "served"} or a self-naming reason,
 * counted - and the class's only throw is its construction guard. Z1e: a served copy must
 * observe the frame's own draws, so everything already recorded is flushed before the copy
 * is recorded, unconditionally. Z8/Z2: the served-copy set belongs to the present, never the
 * frame id, and a cached copy is reused only while its content marker stands.
 * <p>
 * Every gate up to the host route's idle wait is CPU work: the host proxy answers the routing
 * facts, a real {@link VulkanTextureRegistry} on a context shell answers the blit refusal
 * (no mirror registered for the destination, so the native route declines without touching a
 * device), and the host route ends at the proxy's {@code waitForIdle() = false}. The one part
 * no device-less test can drive is the blit submission itself; what remains structural is
 * documented
 */
class TextureCopyOrderAndRefusalContractTest {

    private static final long FRAME_IMAGE = 0xF00DL;

    /** X7 executed: a refused copy is a self-naming reason value at every CPU gate, never an exception. */
    @Test
    void refusalsAreReasonValuesAtEveryGate() throws ReflectiveOperationException {
        TextureCopyService service = new TextureCopyService(host(defaults(), new AtomicInteger(), new ArrayList<>()));

        String invalid = service.serveTextureCopy(0, 0, 0, 0, 0, 0, 16, 16, 0);
        assertTrue(invalid.startsWith("refused-invalid arguments:"),
                "a zero destination names itself: " + invalid);
        String badArea = service.serveTextureCopy(7, 0, 0, 0, 0, 0, 0, 16, 0);
        assertTrue(badArea.startsWith("refused-invalid arguments:"),
                "a zero-area rectangle names itself: " + badArea);
        String level = service.serveTextureCopy(7, 2, 0, 0, 0, 0, 16, 16, 0);
        assertTrue(level.startsWith("refused-level 2"),
                "a non-zero level names itself and the level-0 rule: " + level);
        String unowned = service.serveTextureCopy(7, 0, 0, 0, 0, 0, 16, 16, 31);
        assertTrue(unowned.contains("read framebuffer 31 is not an image this renderer owns"),
                "an unowned read framebuffer names itself: " + unowned);
        assertEquals(4, longField(service, "textureCopiesRefused"),
                "every refusal is counted through the one exit");
        assertThrows(IllegalArgumentException.class, () -> new TextureCopyService(null),
                "the class's only throw is the construction guard");
    }

    /** The rectangle-fit gate executed against the frame target's own extent. */
    @Test
    void aRectangleOutsideTheSourceImageIsRefused() {
        TextureCopyService service = new TextureCopyService(host(defaults(), new AtomicInteger(), new ArrayList<>()));
        String answer = service.serveTextureCopy(7, 0, 0, 0, 0, 0, 999, 999, 0);
        assertTrue(answer.contains("is not inside the 256x256 image"),
                "the rectangle is measured against the source image's real extent: " + answer);
    }

    /**
     * Z1e executed as far as the device allows: with a well-formed request the host route
     * flushes the pending work exactly once, unconditionally (the proxy never reports pending
     * work, so a gated flush would not have run at all), and ahead of the idle wait.
     */
    @Test
    void theHostRouteFlushesUnconditionallyBeforeWaiting() {
        AtomicInteger flushes = new AtomicInteger();
        List<String> order = new ArrayList<>();
        TextureCopyService service = new TextureCopyService(host(defaults(), flushes, order));

        String answer = service.serveTextureCopy(7, 0, 0, 0, 0, 0, 64, 64, 0);
        assertTrue(answer.contains("the GPU did not confirm the draws"),
                "the proxy's idle refusal ends the host route with its own reason: " + answer);
        assertEquals(1, flushes.get(),
                "the flush ran even though the host never reported pending work - the"
                        + " measured panorama regression was the flush gated on that predicate");
        assertEquals(List.of("flush", "waitForIdle"), order,
                "the flush precedes the idle wait");
    }

    /**
     * Z8/Z2 executed: a seeded cache entry whose content marker still stands is answered
     * "served" with no flush and no device work at all, and one whose marker the frame's
     * immediate windows moved past is re-served and counted.
     */
    @Test
    void cacheReuseLivesAndDiesByTheContentMarker() throws ReflectiveOperationException {
        AtomicInteger flushes = new AtomicInteger();
        Map<String, Object> facts = defaults();
        TextureCopyService service = new TextureCopyService(host(facts, flushes, new ArrayList<>()));

        long marker = copyMarker(facts);
        setLongField(service, "textureCopyPresent", 1L);
        invokePutCopyCache(service, -1, 7, 0, 0, 0, 0, 0, 64, 64, FRAME_IMAGE, marker);

        String hit = service.serveTextureCopy(7, 0, 0, 0, 0, 0, 64, 64, 0);
        assertEquals("served", hit, "a cache entry whose marker stands answers served");
        assertEquals(1, longField(service, "textureCopiesReusedInFrame"), "the reuse is counted");
        assertEquals(0, flushes.get(),
                "a cache hit returns before the flush - nothing device-bound ran");

        // Z2: an immediate window since the serve means the content may have moved - the blur
        // passes of the title panorama exactly. The same request must not be elided.
        facts.put("immediateWindowsThisFrame", 1);
        String miss = service.serveTextureCopy(7, 0, 0, 0, 0, 0, 64, 64, 0);
        assertNotEquals("served", miss, "a moved marker never answers from the cache");
        assertEquals(1, longField(service, "textureCopiesReServedAfterContentChange"),
                "the re-serve after the content moved is counted, not silent");
        assertEquals(1, flushes.get(), "the re-serve pays the full copy path again");
    }

    /**
     * Z8 executed: the cache belongs to the present serial. A screen does not advance the
     * frame id, so keying on it served the menu's panorama from the first frame forever;
     * moving only the present serial must empty the set while the frame id stands still.
     */
    @Test
    void theCacheIsRekeyedByThePresentNotTheFrame() throws ReflectiveOperationException {
        Map<String, Object> facts = defaults();
        TextureCopyService service = new TextureCopyService(host(facts, new AtomicInteger(), new ArrayList<>()));
        setLongField(service, "textureCopyPresent", 1L);
        invokePutCopyCache(service, -1, 7, 0, 0, 0, 0, 0, 64, 64, FRAME_IMAGE, copyMarker(facts));

        facts.put("presentSerial", 2L);
        // frameId deliberately unmoved: the rekey must not read it.
        String answer = service.serveTextureCopy(7, 0, 0, 0, 0, 0, 64, 64, 0);
        assertNotEquals("served", answer, "a new present starts from an empty served-copy set");
        assertEquals(0, longField(service, "textureCopiesReusedInFrame"),
                "nothing is reused across the present boundary");
        assertEquals(2L, longField(service, "textureCopyPresent"),
                "the set's owner is the present serial");
    }

    /**
     * Structural exception: inside the device route, the recorded
     * blit is submitted before "served" is answered. The submit is a device operation a
     * device-less test cannot reach - the blit refusal above always ends the native route
     * first - so the ordering is pinned in the source shape.
     */
    @Test
    void theRecordedBlitIsSubmittedBeforeServedIsAnswered() throws IOException {
        String method = serveTextureCopyBody(source());
        int flushAt = method.indexOf("this.host.flushPendingBeforeGlDraw();");
        int blitAt = method.indexOf("blitInto(");
        int submitAt = method.indexOf("facet$flushBatchedSubmits(VulkanContext.FlushSubmitCaller.TEXTURE_STANDALONE);");
        int servedAt = method.indexOf("return \"served\";", Math.max(submitAt, 0));
        assertTrue(flushAt >= 0, "recorded work is flushed before the copy is recorded");
        assertTrue(blitAt > flushAt, "the copy is recorded after that flush");
        assertTrue(submitAt > blitAt,
                "the recorded blit is submitted immediately, not left to the frame boundary");
        assertTrue(servedAt > submitAt, "\"served\" is answered only after the submit");
    }

    /**
     * #1561 submit coalescing, structural for the same device-bound reason as above: the native route
     * queues the source recording (no flush), records the blit behind it, and the blit's one flush
     * submits both - while every refusal after queueing flushes the queued source itself, so the host
     * route's device wait never waits on merely queued work.
     */
    @Test
    void theSourceQueuesAndTheBlitFlushCarriesBoth() throws IOException {
        String method = serveTextureCopyBody(source());
        int queueAt = method.indexOf("this.host.queueCopySource()");
        int blitAt = method.indexOf("blitInto(");
        int flushAt = method.indexOf(
                "facet$flushBatchedSubmits(VulkanContext.FlushSubmitCaller.TEXTURE_STANDALONE);", blitAt);
        assertTrue(queueAt >= 0, "the source is queued, not flushed, before the copy");
        assertTrue(blitAt > queueAt, "the blit is recorded behind the queued source entry");
        assertTrue(flushAt > blitAt, "one flush after the blit submits source and blit together");
        assertTrue(method.indexOf("this.host.submitCopySource()", queueAt) < 0
                        || method.indexOf("this.host.submitCopySource()", queueAt) > flushAt,
                "no flushing source submit remains on the native route after the queue");
        int refusalFlush = method.indexOf("if (copySourceQueued) {", flushAt);
        assertTrue(refusalFlush > flushAt,
                "a blit refusal after queueing flushes the queued source before the host route");
    }

    // -- harness -----------------------------------------------------------------------------

    private static Map<String, Object> defaults() {
        Map<String, Object> facts = new HashMap<>();
        facts.put("frameId", 1L);
        facts.put("presentSerial", 1L);
        facts.put("targetWidth", 256);
        facts.put("targetHeight", 256);
        facts.put("lastDrawnEpoch", 3L);
        facts.put("lastDrawnFrame", 1L);
        facts.put("immediateWindowsThisFrame", 0);
        facts.put("mainTargetIdentity", 0L);
        facts.put("currentRenderTargetIsMain", true);
        facts.put("identityForFramebufferName", Long.MIN_VALUE);
        facts.put("identityForColorTexture", Long.MIN_VALUE);
        return facts;
    }

    /** The marker exactly as serveTextureCopy computes it, so a seeded entry matches. */
    private static long copyMarker(Map<String, Object> facts) {
        return (((Number) facts.get("lastDrawnEpoch")).longValue() * 1000003L
                + ((Number) facts.get("lastDrawnFrame")).longValue()) * 131071L
                + ((Number) facts.get("immediateWindowsThisFrame")).intValue();
    }

    /**
     * A proxy host: the map answers the facts a test sets, {@code flushPendingBeforeGlDraw}
     * and {@code waitForIdle} record their order, the frame target is a proxy whose colour
     * image is {@link #FRAME_IMAGE} at the target extent, and the registry is a real one on a
     * context shell - its blit refusal for an unregistered destination is pure CPU.
     */
    private static TextureCopyService.Host host(Map<String, Object> facts, AtomicInteger flushes,
            List<String> order) {
        FrameImageTarget frameTarget = (FrameImageTarget) Proxy.newProxyInstance(
                TextureCopyOrderAndRefusalContractTest.class.getClassLoader(),
                new Class<?>[] {FrameImageTarget.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "colorImage" -> FRAME_IMAGE;
                    case "colorView" -> 0L;
                    case "depthImage" -> 0L;
                    case "colorImageSampled" -> false;
                    case "colorImageLayout" -> 0;
                    default -> defaultValue(method.getReturnType());
                });
        VulkanContext context;
        try {
            context = TestInstances.allocate(VulkanContext.class);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("the context shell could not be allocated", error);
        }
        VulkanTextureRegistry registry = new VulkanTextureRegistry(context);
        return (TextureCopyService.Host) Proxy.newProxyInstance(
                TextureCopyOrderAndRefusalContractTest.class.getClassLoader(),
                new Class<?>[] {TextureCopyService.Host.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "flushPendingBeforeGlDraw":
                            flushes.incrementAndGet();
                            order.add("flush");
                            return null;
                        case "waitForIdle":
                            order.add("waitForIdle");
                            return false;
                        case "frameTarget":
                            return frameTarget;
                        case "registry":
                            return registry;
                        default:
                            Object fact = facts.get(method.getName());
                            return fact != null ? fact : defaultValue(method.getReturnType());
                    }
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (type == long.class) return 0L;
        if (type == int.class) return 0;
        if (type == boolean.class) return false;
        if (type == float.class) return 0.0f;
        return null;
    }

    private static void invokePutCopyCache(TextureCopyService service, int existingIndex, int destName,
            int level, int xoffset, int yoffset, int x, int y, int width, int height, long image, long marker)
            throws ReflectiveOperationException {
        Method method = TextureCopyService.class.getDeclaredMethod("putCopyCache", int.class, int.class,
                int.class, int.class, int.class, int.class, int.class, int.class, int.class, long.class, long.class);
        method.setAccessible(true);
        method.invoke(service, existingIndex, destName, level, xoffset, yoffset, x, y, width, height, image, marker);
    }

    private static void setLongField(Object target, String name, long value) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.setLong(target, value);
    }

    private static long longField(Object target, String name) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.getLong(target);
    }

    /** The native-copy method's own text: from its signature to the host-route section. */
    private static String serveTextureCopyBody(String source) {
        int start = source.indexOf("public String serveTextureCopy(");
        assertTrue(start >= 0, "serveTextureCopy exists");
        int end = source.indexOf("// ---- the host route", start);
        assertTrue(end > start, "the host-route section still follows the native path");
        return source.substring(start, end);
    }

    private static String source() throws IOException {
        return Files.readString(sourcePath(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java"));
    }

    private static Path sourcePath(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException(
                "cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }
}

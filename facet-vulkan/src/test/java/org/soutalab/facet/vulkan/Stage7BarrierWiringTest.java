package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry;

/**
 * Stage 5 stage 7 (S7-d), the barrier contract's final form, pinned in the house
 * source-contract style. The contract, as the shipped code already implements it and as
 * this stage fixes it: a queue-position operation (a framebuffer or texture-image copy, a
 * blit, a clear, a framebuffer bind, a readback) is confirmed by first draining the queued
 * immediate work through the backend's ordering funnel
 * ({@code facet$flushPendingForGlDrawCause}, cause-stamped for the window census) and
 * then executing in a fresh command buffer of its own, or - for the CPU-side copy family -
 * by filing into the pending-raw-write stream whose application is gated ahead of any
 * batch that would sample it. Batch segments are confirmed at the same funnel's far side
 * by {@code facet$flushBatchSegment} and its {@code BatchDrawSink}. The barrier targets
 * are the adjudicated set: {@code SEM_COPY_TEX_IMAGE} (52), {@code SEM_COPY_TEX_SUB_IMAGE}
 * (53, included by the stage-7 entry adjudication), {@code SEM_COPY_IMAGE_SUB_DATA} (79),
 * {@code SEM_BLIT_FRAMEBUFFER} (78), {@code SEM_READ_PIXELS} (70),
 * {@code SEM_BIND_FRAMEBUFFER} (28) and the clear family (29/30/31); the copy family's
 * static transformer entrances funnel into the same instance handlers the dispatch cases
 * call, so the coverage does not depend on which door a mod's call arrives through. The
 * pass boundary's owner is named in the stage-7 landing record: the backend's GL-draw
 * window machinery, whose operations these tests pin.
 * <p>
 * Issue #451 conversion: the adjudicated target ids, the census cause
 * classification and the framebuffer bind seat are executed below; the
 * remaining pins are structural - the dispatch route table and the funnel
 * seats inside device-bound recording are code shape, per AGENTS.md.
 */
class Stage7BarrierWiringTest {

    private static final String ROOT = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";
    // E4-c: the dispatch and its static entrances live in the capture entry now.
    private static final String FRONTEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java";
    private static final String BACKEND = ROOT + "Lane2ImmediateRecorder.java";
    private static final String COPY_SIDE = ROOT + "CopyReadSide.java";
    private static final String COPY_SERVICE = ROOT + "TextureCopyService.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
    }

    private static int occurrences(String source, String needle) {
        int count = 0;
        for (int at = source.indexOf(needle); at >= 0; at = source.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
    }

    /** The text from the first occurrence of {@code start} to the next occurrence of {@code end}. */
    private static String segment(String source, String start, String end) {
        int from = source.indexOf(start);
        assertTrue(from >= 0, "segment start present: " + start);
        int to = source.indexOf(end, from + start.length());
        assertTrue(to > from, "segment end present after start: " + end);
        return source.substring(from, to);
    }

    @Test
    @DisplayName("the dispatch routes every adjudicated barrier target to its handler")
    void dispatchRoutesEveryBarrierTarget() throws IOException {
        String frontend = read(FRONTEND);
        assertTrue(segment(frontend, "case SEM_COPY_TEX_IMAGE:", "case SEM_COPY_TEX_SUB_IMAGE:")
                        .contains("noteTextureCopy("),
                "copyTexImage is served through the texture-copy handler");
        assertTrue(segment(frontend, "case SEM_COPY_TEX_SUB_IMAGE:", "case SEM_COPY_IMAGE_SUB_DATA:")
                        .contains("noteTextureCopy("),
                "copyTexSubImage (53, in the target set by adjudication) takes the same handler");
        assertTrue(segment(frontend, "case SEM_COPY_IMAGE_SUB_DATA:", "case SEM_TEX_PARAM_I:")
                        .contains("copyImageSubData("),
                "copyImageSubData takes the CPU-side copy handler");
        assertTrue(segment(frontend, "case SEM_BLIT_FRAMEBUFFER:", "case SEM_COPY_TEX_IMAGE:")
                        .contains("noteBlitFramebuffer("),
                "blitFramebuffer takes the blit handler");
        assertTrue(segment(frontend, "case SEM_READ_PIXELS:", "case SEM_FOG_I:")
                        .contains("serveReadPixels("),
                "readPixels takes the readback handler");
        assertTrue(segment(frontend, "case SEM_BIND_FRAMEBUFFER:", "case SEM_BLIT_FRAMEBUFFER:")
                        .contains("bindFramebuffer((int) c[0], (int) c[1]);"),
                "bindFramebuffer takes the bind handler");
        assertTrue(segment(frontend, "case SEM_CLEAR:", "case SEM_CLEAR_COLOR:")
                        .contains("recordClear((int) c[0]);"),
                "clear takes the clear record");
        // q-1162: the clear setters enter through the GLSM handlers, which mirror
        // into the FramebufferClearState latch, so both clear ledgers stay in step
        // whichever door the call arrives through.
        assertTrue(segment(frontend, "case SEM_CLEAR_COLOR:", "case SEM_CLEAR_DEPTH:")
                        .contains("GLSMBlend.glClearColor("),
                "clearColor takes the GLSM clear-colour handler");
        assertTrue(segment(frontend, "case SEM_CLEAR_DEPTH:", "case SEM_LINE_WIDTH:")
                        .contains("GLSMDepthStencilAlpha.glClearDepth("),
                "clearDepth takes the GLSM clear-depth handler");
    }

    @Test
    @DisplayName("the copy family's static entrances funnel into the same handlers")
    void staticEntrancesFunnelToTheSameHandlers() throws IOException {
        String frontend = read(FRONTEND);
        // E4-c form: the entry's static entrances are its transformer routes, and they funnel
        // into the same instance handlers the dispatch cases call.
        assertTrue(segment(frontend, "public static void framebufferTexture2DRoute",
                        "public static void namedFramebufferTexture")
                        .contains("entry.framebufferTexture2D("),
                "the framebufferTexture2D transformer route reaches the attachment handler");
        assertTrue(segment(frontend, "public static void bindFramebufferRoute",
                        "// ---- attribute stacks")
                        .contains("entry.bindFramebuffer(target, name);"),
                "the bindFramebuffer transformer route reaches the bind handler");
        assertTrue(segment(frontend, "public static void bindFramebufferRoute",
                        "// ---- attribute stacks")
                        .contains("FramebufferBindings.current().bind(target, name);"),
                "with no entry installed the route still lands on the bindings seat");
        assertTrue(frontend.contains("vulkanBackend().facet$readPixels(FramebufferBindings.current().readFramebuffer()"),
                "the readback serve reaches the backend's readPixels entry");
        assertTrue(frontend.contains("vulkan.facet$getTexImage(NativeTextureBindings.current().texture2d()"),
                "the getTexImage serve reaches the backend's readback entry");
    }

    @Test
    @DisplayName("the copy side drains queued work through the funnel before it executes")
    void copySideFlushesBeforeExecuting() throws IOException {
        String copySide = read(COPY_SIDE);
        assertTrue(occurrences(copySide, "GlDrawWindowCensus.CAUSE_COPY_ORDER") >= 2,
                "both the depth copy and the copy service's host flush stamp the copy-order cause");
        assertTrue(copySide.contains("facet$flushPendingForGlDrawCause(GlDrawWindowCensus.CAUSE_COPY_ORDER)"),
                "the depth copy drains through the ordering funnel before recording its copy");
    }

    @Test
    @DisplayName("the texture copy service orders every serve through its host contract")
    void copyServiceOrdersThroughItsHost() throws IOException {
        String service = read(COPY_SERVICE);
        assertTrue(service.contains("void flushPendingBeforeGlDraw();"),
                "the host contract names the ordering flush");
        assertTrue(occurrences(service, "this.host.flushPendingBeforeGlDraw();") >= 2,
                "the texture-copy and readback serves both flush before executing");
    }

    @Test
    @DisplayName("the ordering funnel reaches the window flush")
    void funnelReachesTheWindowFlush() throws IOException {
        String backend = read(BACKEND);
        assertTrue(segment(backend, "void facet$flushPendingForGlDrawCause(int cause)",
                        "void flushPendingBeforeGlDraw() {")
                        .contains("flushPendingBeforeGlDraw();"),
                "the cause-stamping funnel delegates to the window flush");
    }

    @Test
    @DisplayName("batch segments are confirmed at the funnel's far side")
    void batchSegmentsAreConfirmed() throws IOException {
        String backend = read(BACKEND);
        assertTrue(backend.contains("boolean facet$flushBatchSegment()"),
                "the segment confirmation receiver exists");
        assertTrue(backend.contains("private final class BatchDrawSink implements"),
                "the batch draw sink is the segment receiver's partner");
        assertTrue(occurrences(backend, "facet$flushBatchSegment();") >= 3,
                "the drain confirms segments at its named points");
    }

    @Test
    @DisplayName("clears take an ordered position against queued work")
    void clearsTakeAnOrderedPosition() throws IOException {
        String frontend = read(FRONTEND);
        String backend = read(BACKEND);
        assertTrue(segment(frontend, "private void recordClear(int mask)",
                        "public static void setCapability")
                        .contains("vulkan.facet$gameClear(mask, FramebufferBindings.current().drawFramebuffer());"),
                "a non-main clear is handed to the backend at its queue position");
        assertTrue(backend.contains("public void flushBeforeClear(int mask)"),
                "the backend's clear-ordering flush exists for the main route");
    }

    @Test
    @DisplayName("framebuffer binds stamp their ordering cause at the funnel")
    void bindsStampTheOrderingCause() throws IOException {
        String backend = read(BACKEND);
        String bindFlush = segment(backend, "facet$flushPendingForGlDrawCause(this.flushEntryHint",
                "this.pendingGlDrawLeavingMainToDefault = previousLeavingMainToDefault;");
        assertTrue(bindFlush.contains("GlDrawWindowCensus.CAUSE_BIND_FRAMEBUFFER_RAW")
                        && bindFlush.contains("GlDrawWindowCensus.CAUSE_BIND_FRAMEBUFFER_MAIN")
                        && bindFlush.contains("GlDrawWindowCensus.CAUSE_BIND_FRAMEBUFFER_TARGET"),
                "the bind route stamps raw, main and target causes at the one funnel call");
    }


    // ------------------------------------------------------------ execution

    @Test
    void adjudicatedBarrierTargetsCarryTheirDispatchIds() {
        assertEquals(52, DirectGlCaptureEntry.SEM_COPY_TEX_IMAGE, "copyTexImage target id");
        assertEquals(53, DirectGlCaptureEntry.SEM_COPY_TEX_SUB_IMAGE,
                "copyTexSubImage is in the target set by adjudication");
        assertEquals(79, DirectGlCaptureEntry.SEM_COPY_IMAGE_SUB_DATA, "copyImageSubData target id");
        assertEquals(78, DirectGlCaptureEntry.SEM_BLIT_FRAMEBUFFER, "blitFramebuffer target id");
        assertEquals(70, DirectGlCaptureEntry.SEM_READ_PIXELS, "readPixels target id");
        assertEquals(28, DirectGlCaptureEntry.SEM_BIND_FRAMEBUFFER, "bindFramebuffer target id");
        assertEquals(29, DirectGlCaptureEntry.SEM_CLEAR, "clear target id");
        assertEquals(30, DirectGlCaptureEntry.SEM_CLEAR_COLOR, "clearColor target id");
        assertEquals(31, DirectGlCaptureEntry.SEM_CLEAR_DEPTH, "clearDepth target id");
        Set<Integer> ids = new HashSet<>(java.util.List.of(
                DirectGlCaptureEntry.SEM_COPY_TEX_IMAGE, DirectGlCaptureEntry.SEM_COPY_TEX_SUB_IMAGE,
                DirectGlCaptureEntry.SEM_COPY_IMAGE_SUB_DATA, DirectGlCaptureEntry.SEM_BLIT_FRAMEBUFFER,
                DirectGlCaptureEntry.SEM_READ_PIXELS, DirectGlCaptureEntry.SEM_BIND_FRAMEBUFFER,
                DirectGlCaptureEntry.SEM_CLEAR, DirectGlCaptureEntry.SEM_CLEAR_COLOR,
                DirectGlCaptureEntry.SEM_CLEAR_DEPTH));
        assertEquals(9, ids.size(), "no two barrier targets share a dispatch id");
    }

    @Test
    void orderingCausesAreDistinctAndTheLedgerFilesByCause() {
        int[] causes = {GlDrawWindowCensus.CAUSE_OTHER, GlDrawWindowCensus.CAUSE_BIND_FRAMEBUFFER_MAIN,
                GlDrawWindowCensus.CAUSE_BIND_FRAMEBUFFER_TARGET,
                GlDrawWindowCensus.CAUSE_BIND_FRAMEBUFFER_RAW, GlDrawWindowCensus.CAUSE_COPY_ORDER,
                GlDrawWindowCensus.CAUSE_CLEAR_ORDER};
        Set<Integer> distinct = new HashSet<>();
        for (int cause : causes) {
            assertTrue(distinct.add(cause), "ordering causes never alias: " + cause);
        }
        GlDrawWindowCensus.Ledger ledger = new GlDrawWindowCensus.Ledger();
        ledger.noteWindow(GlDrawWindowCensus.CAUSE_COPY_ORDER);
        ledger.noteWindow(GlDrawWindowCensus.CAUSE_COPY_ORDER);
        ledger.noteWindow(GlDrawWindowCensus.CAUSE_BIND_FRAMEBUFFER_MAIN);
        ledger.noteWindow(999);
        assertEquals(2, ledger.totalFor(GlDrawWindowCensus.CAUSE_COPY_ORDER),
                "copy-order windows file under the copy cause");
        assertEquals(1, ledger.totalFor(GlDrawWindowCensus.CAUSE_BIND_FRAMEBUFFER_MAIN),
                "bind windows file under the bind cause");
        assertEquals(1, ledger.totalFor(GlDrawWindowCensus.CAUSE_OTHER),
                "an out-of-range cause folds into other, never lost");
        assertEquals(4, ledger.total(), "every confirmed window is counted once");
    }

    @Test
    void framebufferBindSeatRecordsDrawAndReadSlots() {
        FramebufferBindings bindings = FramebufferBindings.current();
        bindings.reset();
        try {
            assertEquals(0, bindings.drawFramebuffer(), "fresh seat: no draw binding");
            assertEquals(0, bindings.readFramebuffer(), "fresh seat: no read binding");
            assertTrue(bindings.drawIsMain(), "fresh seat counts as main");
            bindings.bind(0x8D40, 7);
            assertEquals(7, bindings.drawFramebuffer(), "GL_FRAMEBUFFER binds the draw slot");
            assertEquals(7, bindings.readFramebuffer(), "and the read slot");
            long serial = bindings.bindSerial();
            bindings.bind(0x8CA8, 9);
            assertEquals(7, bindings.drawFramebuffer(), "GL_READ_FRAMEBUFFER leaves the draw slot");
            assertEquals(9, bindings.readFramebuffer(), "and moves only the read slot");
            assertEquals(serial + 1, bindings.bindSerial(), "every bind bumps the serial");
            bindings.bind(0x8CA9, 11);
            assertEquals(11, bindings.drawFramebuffer(), "GL_DRAW_FRAMEBUFFER moves the draw slot");
            assertEquals(9, bindings.readFramebuffer(), "and leaves the read slot");
            bindings.forgetName(11);
            assertEquals(0, bindings.drawFramebuffer(), "forgetting the bound name clears the draw slot");
            assertEquals(9, bindings.readFramebuffer(), "and leaves the other slot bound");
        } finally {
            bindings.reset();
        }
    }

    private static Path findRepoFile(String repoRelative) {
        return findRepoRoot().resolve(repoRelative);
    }

    private static Path findRepoRoot() {
        Path direct = Paths.get("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java");
        if (Files.exists(direct)) {
            return Paths.get("");
        }
        return Paths.get("..");
    }
}

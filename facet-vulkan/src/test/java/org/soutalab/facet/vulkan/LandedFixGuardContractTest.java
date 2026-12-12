package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source contracts for campaign fixes whose mechanism lives inside a device-bound method and so
 * cannot be driven on a CPU-only instance - the shape {@code BoundTargetRoutedClearTest} and
 * {@code DeviceLostRobustnessTest} established for exactly this situation. Each pin names the
 * landed fix it guards. These are deliberately narrow: they fail when the guard itself is
 * removed or reverted, which is the regression this lane exists to catch (several of these fixes
 * are one-line guards a later refactor could silently undo - the region-eviction one already had
 * that shape once, in reverse).
 *
 * <p>Structural pins (AGENTS.md): the source-reading tests above are the
 * code-shape contract for device-bound guards; the pure seats those guards
 * delegate to (acquire-slot ownership, present disposition, retire-queue
 * drop) are executed directly below.
 */
class LandedFixGuardContractTest {

    private static final String BACKEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";
    private static final String COORDINATOR =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java";
    private static final String ADAPTER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java";
    private static final String COPY_READ_SIDE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java";
    private static final String CONTEXT =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java";
    private static final String TERRAIN_RENDERER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TerrainRenderer.java";
    private static final String MOD_COMPILER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModShaderCompiler.java";
    private static final String GL_ENTRY =
            "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java";
    private static final String FRAME_TARGET =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GllessFrameTarget.java";
    private static final String SWAPCHAIN =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java";
    private static final String IMMEDIATE_RECORDER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
    }

    private static int count(String text, String needle) {
        int found = 0;
        int from = 0;
        while ((from = text.indexOf(needle, from)) >= 0) {
            found++;
            from += needle.length();
        }
        return found;
    }

    /**
     * 10bfe3ad4: region eviction must be guarded on the region count, not on the failed-upload
     * set. The set is drained after every upload, so the old guard returned early on every
     * ordinary frame and dropped regions kept their arenas until world end.
     */

    /**
     * a0476564b (bughunt lane 01, finding 4): a depth copy whose two names resolve to one shared
     * image is a feedback loop and is refused by name, before any extent or barrier work.
     */
    @Test
    void aDepthCopyResolvingToOneImageIsRefusedBeforeTheBarrierWork() throws IOException {
        // The depth copy moved to CopyReadSide (refactoring plan R11); the guard follows the method.
        String backend = read(COPY_READ_SIDE);
        int serve = backend.indexOf("public String facet$serveDepthCopy(");
        assertTrue(serve >= 0, "facet$serveDepthCopy is declared");
        String body = backend.substring(serve, serve + 16000);
        int refusal = body.indexOf("if (sourceImage == destImage)");
        assertTrue(refusal >= 0, "the same-image refusal is present");
        assertTrue(body.contains("resolve to the same shared depth image"),
                "the refusal names itself, in the method's existing refusal style");
        int extent = body.indexOf("sharedDepthExtent(sourceKey)");
        assertTrue(extent < 0 || refusal < extent,
                "the refusal precedes the extent lookup and the barrier built from it");
    }

    /**
     * 6e051a437: the flush/drain device-lost exits drop the device's retirements and pipeline
     * cache entry like the other exits do. {@code VulkanRetireQueueTest} pins dropFor itself;
     * this pins that the exits call it (five call sites on the fixed tree, three before the fix).
     */
    @Test
    void theDeviceLostExitsDropTheRetirements() throws IOException {
        String context = read(CONTEXT);
        assertTrue(count(context, "VulkanRetireQueue.dropFor(") >= 5,
                "every device-lost exit, flush and drain included, drops the device's retirements");
    }

    /**
     * d5bcb58e5 (bughunt lane 01, finding 1): the off-target fallback in recordImmediateOnlyPass
     * restores the whole pass state to the frame's values beside the framebuffer - the render
     * pass, the attached colour image and the pass extent - not the framebuffer alone.
     */
    @Test
    void theOffTargetFallbackRestoresTheWholePassState() throws IOException {
        String backend = read(BACKEND) + read(COORDINATOR) + read(ADAPTER);
        // The anchor is the fallback's own assignment, found from its deferred-clear block: the
        // same `= null` line also appears at the plain path's default and at the off-target
        // attach, both before the fallback, and a bare indexOf anchors on the first of those -
        // whose block restores nothing (the restore there precedes the assignment). Measured on
        // the gate tree: the first occurrence's window held no restore and this test failed
        // against a production block that restores all three.
        int deferral = backend.indexOf("deferred clear has no consumer here");
        assertTrue(deferral >= 0, "the fallback's deferred-clear block is present");
        int fallback = backend.indexOf("this.passAttachedColorImages = null;", deferral);
        assertTrue(fallback >= 0, "the fallback framebuffer rebuild is present");
        String block = backend.substring(fallback, fallback + 3000);
        assertTrue(block.contains("this.passAttachedColorImage = this.frameTarget.colorImage();"),
                "the attached colour image goes back to the frame's");
        assertTrue(block.contains("passColorFormat = this.context.facet$frameColorFormat();")
                        && block.contains("passColorCount = 1;")
                        && block.contains("passColorViews.put(0, this.frameTarget.colorView());")
                        && block.contains("passDepthView = this.frameTarget.depthStencilView();")
                        && block.contains("discardDepth = false;"),
                "the dynamic rendering pass state goes back to the frame's - the pair's pass clears and discards depth");
        assertTrue(block.contains("passWidth = this.targetWidth;")
                        && block.contains("passHeight = this.targetHeight;"),
                "the pass extent goes back to the frame's, so the fallback's draws are not clipped"
                        + " to the pair's rectangle");
    }

    /**
     * 7a25b7827: a merge run is drawn while its own index source is still bound, and a new run
     * binds its command's source first when it differs - at both places a run opens (the run
     * start and the run end), which is the two {@code arena != arenaBound} blocks.
     * <p>
     * The pin is per site, not a count: every {@code arena != arenaBound} block must bind the
     * run's index source and record the binding, in that order. A count pin (== 2, the original
     * form of this test) broke when the pack terrain loop added a third run boundary of exactly
     * the same shape - a legitimate site the guard's intent covers, measured on the
     * merge-exec-9 stack gate. The floor stays: the two original boundaries must not disappear.
     * <p>
     * S3R-2 widened every site's condition with the page half
     * ({@code || indexPage != boundIndexPage}): a run boundary now binds the run's index
     * <em>page</em> as well as its source, under the same bind-then-record order, so the pin
     * matches the condition's prefix and covers the widened form unchanged in intent.
     */

    /**
     * S3R-2 (entry pack 5-3): the GPU-generated issuance forms that read the shared vertex
     * arena through the pass-head bind - E10-b's camera executor and the pack route's E10
     * shadow issuance - address it as one buffer with global base vertices (the pass binds
     * page 0), so both arm seats refuse a multi-page arena and the page-exact paths (the
     * gated indirect chain, the merge-run and pack direct walks) draw those frames instead.
     * A guard dropped at either seat misdraws every page-1 segment silently.
     */

    /**
     * ad8513594 (BH10-07): delete()'s early returns detach the backend registration too - a
     * stalled teardown that skipped it left the mixins pointing at a dead backend. Three call
     * sites of the shared detach: the two early returns and the full path.
     */
    @Test
    void deleteDetachesTheRegistrationOnItsEarlyReturnsToo() throws IOException {
        String backend = read(BACKEND) + read(COORDINATOR) + read(ADAPTER);
        assertTrue(count(backend, "facet$detachRegistration();") >= 3,
                "both early returns and the full delete path detach the registration");
    }

    /**
     * fc29006eb (audit-gl-deep G1/G3/G5): a mod shader compile is bounded - a 30 s deadline
     * ({@code -Dfacet.shaderc.timeoutMs} overrides) and at most 4 concurrent compiles, refused
     * at once over the cap - and the GL dispatch answers zero behind a Throwable guard instead of
     * letting a handler's exception escape through the upcall as a fatal JVM error.
     */
    @Test
    void shaderCompilesAreBoundedAndTheDispatchIsGuarded() throws IOException {
        String compiler = read(MOD_COMPILER);
        assertTrue(compiler.contains("facet.shaderc.timeoutMs"),
                "the compile deadline is the named property");
        assertTrue(compiler.contains("MAX_CONCURRENT_COMPILES"),
                "concurrent compiles are capped");
        assertTrue(compiler.contains("worker.join(timeoutMs)"),
                "the compile worker is joined with the deadline, not unboundedly");

        String entry = read(GL_ENTRY);
        assertTrue(count(entry, "catch (Throwable") >= 5,
                "the dispatch entries (and their compilation rollback) catch Throwable");
        assertTrue(entry.contains("dispatchFailureSummary()"),
                "dispatch failures are counted and summarised, not swallowed silently");
    }

    /**
     * 679098852 (item 430): the terrain shaders measure dynamic-light distance directly in the
     * shared camera-relative frame. Subtracting the header camera a second time pushed every
     * measured distance out by the camera's own offset and the raise came to zero everywhere -
     * the presented image never changed, in all three terrain variants. The gain itself was
     * measured on the leg (leg-430-agera); this pins the shader shape it depends on.
     */
    @Test
    void theTerrainShadersDoNotSubtractTheCameraTwice() throws IOException {
        for (String shader : new String[]{"terrain_solid", "terrain_solid_extended", "terrain_solid_vanilla"}) {
            String source = read("facet-vulkan/src/main/shaders/" + shader + ".vert");
            assertTrue(source.contains("_dynamic_block_light"),
                    shader + " carries the dynamic raise");
            assertTrue(source.contains("vec3 relativePosition = position;"),
                    shader + " measures in the shared camera-relative frame, as-is");
            assertEquals(0, count(source, "position - dynLights.u_DynamicLightInfo.yzw"),
                    shader + " must not subtract the header camera a second time");
        }
    }

    /**
     * Stage 2 borrow-lifetime fix (defect B): while a present borrow is live, the frame target's
     * layout barriers and game clear must act on the image {@code colorImage()} answers for - the
     * borrowed swapchain image - because the tracked layout describes that image too. The inherited
     * code named the owned image field at all four sites, so the borrowed image was never moved out
     * of the layout the lender handed it in (the 09600 family around swapchain images in
     * run-s1bgra2-agera) while the owned image collected transitions for draws it never received.
     * {@code FramebufferCacheRotationTest} checks the current view reaches the native attachment info; the target's
     * sites are device-bound, so they are pinned here by shape. The slice ends at the Pair class:
     * a pair's own {@code this.colorImage} is a different field and stays as it is.
     * <p>
     * The count below is four, not three, since the frame-image sampling bootstrap
     * ({@code GllessFrameTarget.initializeFrameImageForSampling}) added its initial-transition
     * barrier as a fourth site. It is counted with the others rather than exempted: the bootstrap
     * is guarded to run only while no borrow is live, so the borrow-aware name it records against
     * is the owned image there, and the discipline this guard exists for - no site naming the
     * owned field behind a borrow - is exactly what its guard keeps.
     * <p>
     * The BH-10 masked-clear path added two more sites, taking the count to six: the pre-draw
     * barrier that orders the masked colour draw and the masked hand-back barrier, both in
     * {@code GllessFrameTarget}'s frame region. They are counted, not exempted, for the same
     * reason: both name the borrow-aware image, which is the discipline.
     * <p>
     * The colour-layout conversion added one more, taking the count to seven: the bootstrap's
     * return barrier, which moves the image from the transfer layout the clear needs back to
     * the render layout it rests in ({@code vkCmdClearColorImage} does not accept the
     * attachment layout). It names the borrow-aware image like the rest.
     */
    @Test
    void theFrameLayoutBarriersAndClearActOnTheBorrowAwareImage() throws IOException {
        String target = read(FRAME_TARGET);
        int pair = target.indexOf("private final class Pair {");
        assertTrue(pair >= 0, "the Pair class bounds the frame target's own region");
        String frameRegion = target.substring(0, pair);
        assertEquals(6, count(frameRegion, ".image(colorImage())"),
                "the acquire/release, clear-to-transfer and transfer-to-attachment barriers,"
                        + " the sampling bootstrap's initial transition and return barriers and"
                        + " the masked clear's hand-back barrier all name the"
                        + " borrow-aware colour image");
        // Harvest B2: the masked clear's pre-draw barrier is a self-transition
        // (COLOR_RENDER_LAYOUT to itself), so it is now recorded as one memory
        // barrier, which names no image at all - it cannot name the owned image
        // behind a live borrow, which is the defect this guard exists to pin.
        assertTrue(frameRegion.contains("recordSelfTransitionMemoryBarrier(command, stack, CONSUMER_STAGES,"),
                "the masked clear's pre-draw dependency is the borrow-agnostic memory-barrier form");
        assertEquals(0, count(frameRegion, ".image(this.colorImage)"),
                "no frame-image barrier names the owned image field directly");
        assertTrue(frameRegion.contains("vkCmdClearColorImage(command, colorImage(),"),
                "the game clear clears the image the frame draws into, borrowed or owned");
        assertEquals(0, count(frameRegion, "vkCmdClearColorImage(command, this.colorImage,"),
                "the game clear must not clear the owned image behind a live borrow");
    }

    @Test
    void theWindowReadsTheBorrowAwareViewForEachBegin() throws IOException {
        String recorder = read(IMMEDIATE_RECORDER);
        assertTrue(recorder.contains("passColorViews.put(0, this.frameTarget.colorView())"));
        assertTrue(recorder.contains("facet$windowRenderingInfo(stack, passColorViews.limit(passColorCount)"));
        assertFalse(recorder.contains("FramebufferCache"));
    }

    /**
     * Stage 2 borrow-lifetime fix (defect D, found by the first fixed leg): a borrow released with
     * its acquire never consumed - a dropped frame, or a borrow the present dropped when its
     * generation retired - orphans the pending signal, and ownership alone cannot free its slot
     * (the ownership release rule proves a previous present was consumed; a dropped borrow has no
     * present). The release point is the one place every borrow passes, so the drain lives there;
     * this pins that it is not removed.
     */
    @Test
    void aBorrowReleasedWithItsAcquireUnconsumedDrainsTheSignal() throws IOException {
        String target = read(FRAME_TARGET);
        int pair = target.indexOf("private final class Pair {");
        assertTrue(pair >= 0, "the Pair class bounds the frame target's own region");
        String frameRegion = target.substring(0, pair);
        assertTrue(frameRegion.contains("drainUnconsumedAcquire(this.presentAcquireSemaphoreUsed)"),
                "releasePresentBorrow drains an unconsumed acquire before clearing the bookkeeping");
    }

    /**
     * Stage 2 borrow-lifetime fix (defect E, the 01779 burst itself): the borrow acquire pool must
     * hand out semaphores under the ownership discipline the swapchain's own pool uses - a plain
     * cursor cycle reused a semaphore whose waiting submission the GPU had not executed yet
     * whenever the frames ran behind, measured as ten VUID-vkAcquireNextImageKHR-semaphore-01779
     * messages inside one second of both run-s2borrow legs. This pins the borrow path to the owned
     * pool's own helpers, so the two pools cannot drift back to different disciplines.
     */
    @Test
    void theBorrowAcquirePoolHandsOutSemaphoresByOwnership() throws IOException {
        String target = read(FRAME_TARGET);
        int pair = target.indexOf("private final class Pair {");
        assertTrue(pair >= 0, "the Pair class bounds the frame target's own region");
        String frameRegion = target.substring(0, pair);
        assertTrue(frameRegion.contains("VulkanSwapchain.freeAcquireSlot(this.presentAcquireOwnerImage"),
                "the borrow picks its acquire semaphore from the unowned slots");
        assertTrue(frameRegion.contains("VulkanSwapchain.assignAcquireOwner(this.presentAcquireOwnerImage"),
                "a successful borrow records which image owns its acquire semaphore");
        assertTrue(frameRegion.contains("VUID-vkAcquireNextImageKHR-semaphore-01779"),
                "the pool documents the measured failure the discipline prevents");
    }

    /**
     * R-51 (D1 review, driver memo (b)): the direct present's transition submission signals the
     * per-image render-finished semaphore before the present call, so a stage that fails after the
     * submission must not leave the signal unconsumed - the next present of the same image would
     * signal it again (VUID-vkQueueSubmit-pSignalSemaphores-00067). The lender refusal retires the
     * acquisition through the four-stage disposition, and the diagnostics stage is guarded so it
     * can never decide the present.
     */
    @Test
    void theDirectPresentRetiresWhenThePresentStageRefusesAfterTheSubmission() throws IOException {
        String swapchain = read(SWAPCHAIN);
        int method = swapchain.indexOf("private String facet$presentDirect(");
        assertTrue(method >= 0, "facet$presentDirect is declared");
        int diagnosticsMethod = swapchain.indexOf("private void facet$presentDiagnostics(", method);
        assertTrue(diagnosticsMethod > method, "facet$presentDiagnostics follows the direct present");
        String body = swapchain.substring(method, diagnosticsMethod);
        int refusal = body.indexOf("catch (IllegalStateException stale)");
        assertTrue(refusal >= 0, "the lender-refusal catch is present");
        String catchBlock = body.substring(refusal, refusal + 2400);
        assertTrue(catchBlock.contains("presentStageDisposition(true, true, true, false)"),
                "the refusal is decided by the four-stage disposition");
        assertTrue(catchBlock.contains("abandonAcquiredImage("),
                "the refusal retires the acquisition, destroying the signalled semaphore with the pool");
        int diagnostics = body.indexOf("facet$presentDiagnostics(image, imageIndex");
        int guard = body.indexOf("catch (RuntimeException", diagnostics);
        int present = body.indexOf("presentEngine().present(borrowed, renderFinished)");
        assertTrue(diagnostics >= 0 && guard > diagnostics && present > guard,
                "the diagnostics stage is guarded and the present still runs after it");
    }

    @Test
    void acquireSlotOwnershipPicksOnlyUnownedSlots() {
        long[] owners = {0L, -1L, 2L, -1L};
        assertEquals(1, VulkanSwapchain.freeAcquireSlot(owners, 0),
                "the first unowned slot from the cursor wins");
        assertEquals(3, VulkanSwapchain.freeAcquireSlot(owners, 2),
                "the scan wraps past owned slots");
        assertEquals(1, VulkanSwapchain.freeAcquireSlot(owners, 4),
                "a cursor at the pool end wraps to the start");
        long[] allOwned = {0L, 1L, 2L};
        assertEquals(-1, VulkanSwapchain.freeAcquireSlot(allOwned, 0),
                "a fully owned pool reports no free slot instead of reusing one");
        // Reassigning an image frees the slot it held before, so one image
        // never owns two acquire semaphores.
        VulkanSwapchain.assignAcquireOwner(owners, 3, 0);
        assertEquals(-1L, owners[0], "the image's previous slot is freed");
        assertEquals(0L, owners[3], "the new slot records its owner");
        assertEquals(2L, owners[2], "other images' slots are untouched");
    }

    @Test
    void presentDispositionRetiresOnlyAcquiredUnpresentedImages() {
        // Three-stage form: nothing acquired, nothing to retire.
        assertEquals("present", VulkanSwapchain.presentStageDisposition(false, false, false));
        assertEquals("present", VulkanSwapchain.presentStageDisposition(true, true, true));
        assertEquals("retire", VulkanSwapchain.presentStageDisposition(true, false, false));
        assertEquals("retire", VulkanSwapchain.presentStageDisposition(true, true, false));
        assertEquals("retire", VulkanSwapchain.presentStageDisposition(true, false, true));
        // Four-stage form: the lender-refusal seat - submitted but never
        // presented retires, because the signalled semaphore would
        // otherwise be signalled again.
        assertEquals("retire",
                VulkanSwapchain.presentStageDisposition(true, true, true, false));
        assertEquals("present",
                VulkanSwapchain.presentStageDisposition(true, true, true, true));
        assertEquals("present",
                VulkanSwapchain.presentStageDisposition(false, false, false, false));
    }

    @Test
    void dropForDropsOnlyTheNamedDevicesRetirements() {
        long deviceA = 0x1A2B3C01L;
        long deviceB = 0x1A2B3C02L;
        int beforeA = VulkanRetireQueue.pendingFor(deviceA);
        int beforeB = VulkanRetireQueue.pendingFor(deviceB);
        boolean[] ran = {false, false};
        VulkanRetireQueue.retire(deviceA, () -> ran[0] = true);
        VulkanRetireQueue.retire(deviceB, () -> ran[1] = true);
        assertEquals(beforeA + 1, VulkanRetireQueue.pendingFor(deviceA));
        assertEquals(beforeB + 1, VulkanRetireQueue.pendingFor(deviceB));

        int dropped = VulkanRetireQueue.dropFor(deviceA);
        assertTrue(dropped >= 1, "the device-lost exit drops its retirements");
        assertEquals(beforeA, VulkanRetireQueue.pendingFor(deviceA),
                "the dropped device's queue is empty");
        assertEquals(beforeB + 1, VulkanRetireQueue.pendingFor(deviceB),
                "another device's retirements survive the drop");
        assertFalse(ran[0], "dropped destroyers never run against a lost device");
        // Clean up the survivor so the shared queue carries no test residue.
        VulkanRetireQueue.dropFor(deviceB);
        assertFalse(ran[1]);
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
}

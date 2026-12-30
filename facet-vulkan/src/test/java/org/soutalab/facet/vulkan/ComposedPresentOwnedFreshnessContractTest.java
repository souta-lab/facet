package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Issue #1494: the composed present's owned-image freshness gate. The direct present
 * refuses to present a borrowed image the frame never touched
 * ({@code VulkanSwapchain.facet$borrowPresentUntouched}); the composed present had no
 * counterpart - it blitted the frame target's owned colour image unconditionally. While
 * frames borrow, nothing overwrites the owned image, so a present that fell back to the
 * composed form (for example after a borrow was invalidated between the frame's
 * recording and its present) served whatever frame the owned image last held,
 * indefinitely.
 *
 * The gate: {@code GllessFrameTarget} tracks whether the current frame wrote its owned
 * image ({@code ownedColorWritten}, the composed counterpart of
 * {@code borrowedColorWritten}), and both present bodies refuse the composed present
 * while it stands false, leaving the previous image on screen - the same disposition
 * as a dropped borrow. The flag's lifecycle seats are device-bound (they run inside
 * Vulkan recordings and swapchain acquires), so they cannot be executed headless;
 * their shape is the contract, pinned below in the same form as
 * {@link BorrowExtentGateContractTest} (AGENTS.md).
 */
class ComposedPresentOwnedFreshnessContractTest {

    /** Both present bodies gate the composed branch on the freshness answer. */
    @Test
    void bothPresentBodiesGateTheComposedBranch() throws IOException {
        String source = readRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java");
        String worker = body(source, "void facet$presentDeferredFrameOnWorker(",
                "private boolean facet$presentFrameBody()");
        assertTrue(worker.contains("!facet$ownedImageWrittenThisFrame(\"worker\")"),
                "the worker present body asks the freshness gate for its composed branch");
        assertTrue(worker.contains("} else if (ownedUntouched) {"),
                "the worker body refuses the composed present when the gate answers false");
        String sync = body(source, "private boolean facet$presentFrameBody()",
                "private void dumpFrameIfRequested(");
        assertTrue(sync.contains("!facet$ownedImageWrittenThisFrame(\"sync\")"),
                "the synchronous present body asks the freshness gate for its composed branch");
        assertTrue(sync.contains("} else if (ownedUntouched) {"),
                "the synchronous body refuses the composed present when the gate answers false");
    }

    /** In both bodies the refusal stands between the borrow branch and the composed present. */
    @Test
    void theRefusalStandsBetweenTheDirectAndComposedBranches() throws IOException {
        String source = readRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java");
        String[] bodies = {
                body(source, "void facet$presentDeferredFrameOnWorker(",
                        "private boolean facet$presentFrameBody()"),
                body(source, "private boolean facet$presentFrameBody()",
                        "private void dumpFrameIfRequested("),
        };
        for (String body : bodies) {
            int direct = body.indexOf("presentDirect(funnel.frameTarget)");
            int refusal = body.indexOf("} else if (ownedUntouched) {");
            int composed = body.indexOf("presentImage(funnel.frameTarget.colorImage()");
            assertTrue(direct >= 0 && refusal > direct && composed > refusal,
                    "direct branch, then the refusal, then the composed present");
        }
    }

    /** The borrow seat resets the flag at every frame head it serves. */
    @Test
    void theBorrowSeatResetsTheFlagAtTheFrameHead() throws IOException {
        String source = readRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java");
        String ensure = body(source, "void facet$ensureBorrowedFrameImage()",
                "void runSwapchainProbe()");
        assertTrue(ensure.contains("target.facet$resetOwnedColorWritten();"),
                "a frame head starts with an unwritten owned image");
        int reset = ensure.indexOf("target.facet$resetOwnedColorWritten();");
        int borrow = ensure.indexOf("target.borrowNextPresentImage(");
        assertTrue(reset >= 0 && borrow > reset,
                "the reset precedes the borrow, so a bypassed frame's writes are this frame's");
    }

    /** The flag's write seats on the target: pass attach, colour clear, materialization. */
    @Test
    void theFlagIsSetAtTheOwnedWriteSeats() throws IOException {
        String target = readRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GllessFrameTarget.java");
        String acquire = body(target,
                "public void recordAcquireBarriers(VkCommandBuffer commandBuffer, boolean frameImageAttached)",
                "public boolean frameImageAcquireNeeded()");
        assertTrue(acquire.contains("this.ownedColorWritten = true;"),
                "a pass attach (or a recorded colour clear) on the owned image marks it written");
        String materialize = body(target, "public boolean materializeBorrowedColorToOwned(",
                "public void clearChainPair(");
        assertTrue(materialize.contains("this.ownedColorWritten = true;"),
                "materializing the live borrow into the owned image marks it written");
        assertTrue(target.contains("snapshot.ownedColorWritten = this.ownedColorWritten;")
                        && target.contains("this.ownedColorWritten = snapshot.ownedColorWritten;"),
                "the flag rolls back with the recording snapshot, like borrowedColorWritten");
    }

    private static String body(String source, String startMarker, String endMarker) {
        int start = source.indexOf(startMarker);
        int end = source.indexOf(endMarker, start);
        assertTrue(start >= 0 && end > start, "seat present: " + startMarker);
        return source.substring(start, end);
    }

    private static String readRepoFile(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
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

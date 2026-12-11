package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.PackMatrixMath;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The #445 contract of the Lane 2 window patch: the per-draw matrix work
 * allocates nothing, and the frame-invariant shadow rebase
 * ({@code shadowView * inverse(frameView)}) is composed once per frame -
 * at the frame's first shadow draw - and reused by the rest, with values
 * bit-identical to the per-draw composition it replaced. The composition
 * and its caching are driven behaviourally through the window's seam; the
 * no-allocation shape of the patch itself is pinned at the source seams,
 * in the idiom of {@link PackLane2WindowUniformContractTest}, because the
 * patch sits inside Vulkan recording. That pin is structural (allocation
 * shape inside recording is a code-shape contract per AGENTS.md); the
 * composition algebra and cache discipline are executed directly here.
 */
class PackLane2ShadowRebaseContractTest {

    /** A translation by (10, 20, 30), column-major. */
    private static final float[] SHADOW_VIEW = {
            1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 10, 20, 30, 1};
    /** A Z-90 rotation with translation (1, 2, 3), column-major. */
    private static final float[] FRAME_VIEW = {
            0, 1, 0, 0, -1, 0, 0, 0, 0, 0, 1, 0, 1, 2, 3, 1};
    /** A second frame's views: translation (-5, 0, 7) and a uniform scale. */
    private static final float[] SHADOW_VIEW_2 = {
            1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, -5, 0, 7, 1};
    private static final float[] FRAME_VIEW_2 = {
            2, 0, 0, 0, 0, 2, 0, 0, 0, 0, 2, 0, 0, 1, 0, 1};

    private static PackLane2Windows windows() {
        return new PackLane2Windows(new Lane2CaptureSession(1L));
    }

    /** The pre-fix per-draw sequence: invert the frame view, then multiply. */
    private static float[] perDrawComposition(float[] shadowView, float[] frameView) {
        float[] frameInverse = new float[16];
        assertTrue(PackMatrixMath.invert(frameView, frameInverse));
        float[] composed = new float[16];
        PackMatrixMath.multiply(shadowView, frameInverse, composed);
        return composed;
    }

    @Test
    void composedRebaseMatchesThePerDrawSequenceBitForBit() {
        float[] expected = perDrawComposition(SHADOW_VIEW, FRAME_VIEW);
        float[] actual = windows().composeShadowRebase(SHADOW_VIEW, FRAME_VIEW);
        assertArrayEquals(expected, actual, 0.0f);
    }

    @Test
    void rebaseIsComposedOncePerFrameAndTheSameInstanceReused() {
        PackLane2Windows windows = windows();
        float[] first = windows.composeShadowRebase(SHADOW_VIEW, FRAME_VIEW);
        // A second call under different views - the shape a later shadow
        // draw of the same frame would present - must not recompose: the
        // settled matrix of the frame's first composition comes back.
        float[] second = windows.composeShadowRebase(SHADOW_VIEW_2, FRAME_VIEW_2);
        assertSame(first, second,
                "the rebase is not the one cached instance across the frame's draws");
        assertArrayEquals(perDrawComposition(SHADOW_VIEW, FRAME_VIEW), second, 0.0f);
        assertEquals(1, windows.shadowRebaseComputations(),
                "the composition ran more than once in one frame");
    }

    @Test
    void unavailableRebaseIsSettledForTheFrame() {
        PackLane2Windows windows = windows();
        // A singular frame view cannot be inverted: no rebase this frame.
        assertNull(windows.composeShadowRebase(SHADOW_VIEW, new float[16]));
        // The failure is the frame's outcome, not a per-draw retry: a later
        // call with a sound view still gets no rebase and does not recompose.
        assertNull(windows.composeShadowRebase(SHADOW_VIEW, FRAME_VIEW));
        assertEquals(1, windows.shadowRebaseComputations());
        // Undeclared views (null from the slice read) settle the same way.
        PackLane2Windows undeclared = windows();
        assertNull(undeclared.composeShadowRebase(null, FRAME_VIEW));
        assertNull(undeclared.composeShadowRebase(SHADOW_VIEW, FRAME_VIEW));
        assertEquals(1, undeclared.shadowRebaseComputations());
    }

    @Test
    void bindSettlesANewFrame() {
        PackLane2Windows windows = windows();
        windows.composeShadowRebase(SHADOW_VIEW, FRAME_VIEW);
        // The frame boundary is bind(): the next frame composes afresh from
        // its own views. (The executor and environment are beside the point
        // here - bind only stamps the frame's binding state.)
        windows.bind(null, 0, null, true, true, -1.0f);
        float[] recomposed = windows.composeShadowRebase(SHADOW_VIEW_2, FRAME_VIEW_2);
        assertArrayEquals(perDrawComposition(SHADOW_VIEW_2, FRAME_VIEW_2), recomposed, 0.0f);
        assertEquals(2, windows.shadowRebaseComputations(),
                "the new frame did not recompose its rebase");
    }

    @Test
    void identityAndEqualViewsComposeToTheExpectedRebase() {
        float[] identity = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
        // Identity frame view: the rebase is the shadow view itself.
        assertArrayEquals(SHADOW_VIEW,
                windows().composeShadowRebase(SHADOW_VIEW.clone(), identity.clone()), 0.0f);
        // Equal views: shadow * inverse(shadow) is the identity.
        assertArrayEquals(identity,
                windows().composeShadowRebase(FRAME_VIEW.clone(), FRAME_VIEW.clone()), 1.0e-6f);
        // Identity shadow view: the rebase is the frame view's inverse.
        float[] inverse = new float[16];
        assertTrue(PackMatrixMath.invert(FRAME_VIEW, inverse));
        assertArrayEquals(inverse,
                windows().composeShadowRebase(identity.clone(), FRAME_VIEW.clone()), 0.0f);
    }

    @Test
    void theRebaseCarriesFrameSpaceBackToShadowSpace() {
        // The defining property: rebase * frameView == shadowView, for both
        // fixture frames, so a point the frame view produced lands where the
        // shadow view would have put it.
        for (float[][] pair : new float[][][] {{SHADOW_VIEW, FRAME_VIEW},
                {SHADOW_VIEW_2, FRAME_VIEW_2}}) {
            float[] rebase = windows().composeShadowRebase(pair[0].clone(), pair[1].clone());
            float[] roundTrip = new float[16];
            PackMatrixMath.multiply(rebase, pair[1], roundTrip);
            assertArrayEquals(pair[0], roundTrip, 1.0e-5f);
        }
    }

    @Test
    void mutatingTheInputsAfterComposingDoesNotMoveTheCachedRebase() {
        PackLane2Windows windows = windows();
        float[] shadow = SHADOW_VIEW.clone();
        float[] frame = FRAME_VIEW.clone();
        float[] settled = windows.composeShadowRebase(shadow, frame).clone();
        java.util.Arrays.fill(shadow, 99.0f);
        java.util.Arrays.fill(frame, -99.0f);
        assertArrayEquals(settled, windows.composeShadowRebase(shadow, frame), 0.0f,
                "the cached rebase is a value, not a view of the caller's arrays");
        assertEquals(1, windows.shadowRebaseComputations());
    }

    @Test
    void bindAlsoClearsAnUnavailableSettlement() {
        PackLane2Windows windows = windows();
        assertNull(windows.composeShadowRebase(SHADOW_VIEW, new float[16]));
        windows.bind(null, 0, null, true, true, -1.0f);
        // The next frame is not poisoned by the last frame's singular view.
        assertArrayEquals(perDrawComposition(SHADOW_VIEW, FRAME_VIEW),
                windows.composeShadowRebase(SHADOW_VIEW, FRAME_VIEW), 0.0f);
        assertEquals(2, windows.shadowRebaseComputations());
    }

    // ------------------------------------------------------------ source pins

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        String text = Files.isRegularFile(direct)
                ? Files.readString(direct)
                : Files.readString(Path.of("facet-vulkan").resolve(direct));
        return text.replace("\r\n", "\n");
    }

    private static String bodyBetween(String text, String startMarker, String endMarker) {
        int start = text.indexOf(startMarker);
        assertTrue(start >= 0, "marker not found: " + startMarker);
        int end = text.indexOf(endMarker, start + startMarker.length());
        assertTrue(end > start, "end marker not found after: " + startMarker);
        return text.substring(start, end);
    }

    @Test
    void thePerDrawPatchAllocatesNoMatrixArrays() throws IOException {
        String windows = source("org/soutalab/facet/vulkan/pack/PackLane2Windows.java");
        String patch = bodyBetween(windows,
                "private void patchUniforms(", "private void writeNormalMatrix(");
        assertFalse(patch.contains("new float"),
                "the per-draw patch (or the rebase composition inside it) allocates"
                        + " a matrix array again (#445)");
        assertTrue(patch.contains("shadowRebase(frame)"),
                "the shadow patch no longer goes through the once-per-frame rebase");
        String normal = bodyBetween(windows,
                "private void writeNormalMatrix(", "private boolean readMatrix(");
        assertFalse(normal.contains("new float"),
                "the normal-matrix writer allocates its mat3 again (#445)");
    }
}

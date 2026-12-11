package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.soutalab.facet.vulkan.batch.NonQuadImmediateEmitter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code GL_POINTS} contract (rendering hunt R1-4): a point batch is drawn, not refused.
 * <p>
 * Before this bundle the mode was refused at three independent seats - the drawer's reason
 * table named it unsupported, the index emitter had no expansion for it (so the accept path's
 * {@code indexCount < 0} refusal fired), and the non-quad emitter's non-indexed set did not
 * contain it - while the one consumer that could have drawn it, the DirectGL sink's
 * point-list topology, had no defined point size to draw with. These cases pin the seats
 * that changed: the drawer accepts the mode, the state hash never sets the point bit, and
 * every key fold preserves the bit the accept path sets, on the line bit's terms.
 */
class ImmediatePointsContractTest {

    private static final long BASE_KEY = 0x1234_5678_9ABL;

    @Test
    void theDrawerAcceptsPoints() {
        assertNull(VulkanImmediateDrawer.unsupportedReason(GL11.GL_POINTS),
                "GL_POINTS is a supported draw mode now");
        assertNull(VulkanImmediateDrawer.refusalReason(GL11.GL_POINTS),
                "no refusal reason may be reported for a point batch");
        assertTrue(VulkanImmediateDrawer.isPointMode(GL11.GL_POINTS));
        assertFalse(VulkanImmediateDrawer.isPointMode(GL11.GL_TRIANGLES));
        assertFalse(VulkanImmediateDrawer.isLineMode(GL11.GL_POINTS),
                "points are not lines: the two topology bits stay separate");
        assertTrue(NonQuadImmediateEmitter.isNonQuadMode(GL11.GL_POINTS),
                "the group emitter must accept the mode the drawer accepted");
    }

    @Test
    void thePointBitIsOneBitBesideTheLineBit() {
        assertEquals(1, Long.bitCount(Lane2ImmediateRecorder.POINT_KEY_BIT));
        assertNotEquals(Lane2ImmediateRecorder.LINE_KEY_BIT, Lane2ImmediateRecorder.POINT_KEY_BIT);
        assertEquals(Lane2ImmediateRecorder.LINE_KEY_BIT | Lane2ImmediateRecorder.POINT_KEY_BIT,
                Lane2ImmediateRecorder.TOPOLOGY_KEY_BITS);
    }

    @Test
    void theStateHashNeverSetsEitherTopologyBit() {
        int[] state = Lane2ImmediateRecorder.facet$immediateStandardState(1, true, false, false, false);
        long key = Lane2ImmediateRecorder.facet$stateKey(VulkanImmediateFormats.POSITION_COLOR, state);
        assertEquals(0L, key & Lane2ImmediateRecorder.TOPOLOGY_KEY_BITS,
                "a hash that set the point bit would draw a triangle batch as points");
    }

    @Test
    void theClassFoldPreservesThePointBit() {
        long pointKey = BASE_KEY | Lane2ImmediateRecorder.POINT_KEY_BIT;
        long folded = Lane2ImmediateRecorder.facet$pipelineKey(pointKey, 1);
        assertTrue((folded & Lane2ImmediateRecorder.POINT_KEY_BIT) != 0,
                "a point batch keeps its point bit through the class fold");
        long foldedPlain = Lane2ImmediateRecorder.facet$pipelineKey(BASE_KEY, 1);
        assertEquals(0L, foldedPlain & Lane2ImmediateRecorder.POINT_KEY_BIT,
                "a triangle batch does not gain the point bit");
        assertNotEquals(folded, foldedPlain, "point and triangle batches of one class stay apart");
        assertEquals(pointKey, Lane2ImmediateRecorder.facet$pipelineKey(pointKey, 0),
                "class 0 folds to the key itself, point bit included");
    }

    @Test
    void theColourFoldPreservesThePointBit() {
        long pointKey = BASE_KEY | Lane2ImmediateRecorder.POINT_KEY_BIT;
        long folded = Lane2ImmediateRecorder.facet$pipelineColorKey(pointKey, 2);
        assertEquals(Lane2ImmediateRecorder.POINT_KEY_BIT,
                folded & Lane2ImmediateRecorder.POINT_KEY_BIT,
                "the colour fold must not clear the point flag on a point batch");
        assertEquals(0L, Lane2ImmediateRecorder.facet$pipelineColorKey(BASE_KEY, 2)
                & Lane2ImmediateRecorder.POINT_KEY_BIT,
                "the colour fold must not set the point flag on a triangle batch");
    }

    @Test
    void theBranchFoldPreservesThePointBit() {
        long pass = 0x350000000035L;
        long pointKey = BASE_KEY | Lane2ImmediateRecorder.POINT_KEY_BIT;
        long folded = Lane2ImmediateRecorder.facet$immediateBranchKey(1, pointKey, pass);
        assertTrue((folded & Lane2ImmediateRecorder.POINT_KEY_BIT) != 0,
                "a point batch's branch key keeps the point bit");
        long foldedPlain = Lane2ImmediateRecorder.facet$immediateBranchKey(1, BASE_KEY, pass);
        assertEquals(0L, foldedPlain & Lane2ImmediateRecorder.POINT_KEY_BIT,
                "a triangle batch's branch key never gains the point bit");
        assertNotEquals(folded, foldedPlain, "the point and triangle entries stay separate under one pass");
    }

    /**
     * The standard (fallback) key, executed (issue #451 conversion: it was a source-string
     * pin): the method reads no instance state, so an unconstructed recorder runs it. The
     * standard template's hash never sets a flag bit, so the result is that hash OR-ed with
     * exactly the offered key's flag bits ({@code KEY_FLAG_BITS}: the topology pair and the
     * ITEM lightmap bit) - a point batch's fallback pipeline is the point-list form too, and
     * no other offered-key bit leaks into the standard key.
     */
    @Test
    void theStandardKeyCarriesTheTopologyBits() throws Exception {
        Lane2ImmediateRecorder recorder = TestInstances.allocate(Lane2ImmediateRecorder.class);
        int format = VulkanImmediateFormats.POSITION_COLOR;
        int[] state = Lane2ImmediateRecorder.facet$immediateStandardState(1, true, false, false, false);
        long standard = Lane2ImmediateRecorder.facet$stateKey(format, state);
        assertEquals(0L, standard & Lane2ImmediateRecorder.KEY_FLAG_BITS,
                "the standard template hash itself sets no flag bit");
        long offered = BASE_KEY | Lane2ImmediateRecorder.KEY_FLAG_BITS;
        assertEquals(standard | Lane2ImmediateRecorder.KEY_FLAG_BITS,
                recorder.facet$immediateStandardKey(format, offered, state),
                "the standard key keeps the offered key's flag bits and nothing else");
        assertEquals(standard, recorder.facet$immediateStandardKey(format, BASE_KEY, state),
                "an offered key without flag bits yields the plain standard key");
    }

}

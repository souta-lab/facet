package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.vulkan.DirectGlFrameBridge;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A depth-seed snapshot that is not needed must carry nothing. NONE is the only
 * not-needed shape captureCurrent() builds; a not-needed snapshot carrying
 * targets, images or a borrowed flag disagrees with itself, and the executor
 * reads mainTargetBorrowed for its chain cache key whether or not the seed is
 * needed while silently dropping the targets and images.
 */
class PackDepthSeedSnapshotFrozenEntryContractTest {

    private static ActiveRenderTargets targets() {
        ActiveRenderTargets.RenderTargetView depthView = new ActiveRenderTargets.RenderTargetView(
                0x1234L, 126,
                ActiveRenderTargets.LoadOp.LOAD, ActiveRenderTargets.StoreOp.STORE);
        return new ActiveRenderTargets(List.of(), depthView, 1280, 720);
    }

    private static DirectGlFrameBridge.MainImages images() {
        return new DirectGlFrameBridge.MainImages(0x1111L, 2, 0x2222L, 3, false);
    }

    @Test
    void notNeededSnapshotCarryingAnythingIsRefusedByName() {
        assertThrows(IllegalArgumentException.class,
                () -> new PackDepthSeedSnapshot(false, targets(), null, false));
        assertThrows(IllegalArgumentException.class,
                () -> new PackDepthSeedSnapshot(false, null, images(), false));
        assertThrows(IllegalArgumentException.class,
                () -> new PackDepthSeedSnapshot(false, null, null, true));
        assertThrows(IllegalArgumentException.class,
                () -> new PackDepthSeedSnapshot(false, targets(), images(), true));
    }

    @Test
    void noneAndNeededShapesKeepWorking() {
        assertFalse(PackDepthSeedSnapshot.NONE.needed());
        assertFalse(PackDepthSeedSnapshot.NONE.hasValidTarget());
        assertFalse(PackDepthSeedSnapshot.NONE.requiresSynchronousDrain());

        // Held Lane 3 with an unbound bridge: needed, but no valid target yet.
        PackDepthSeedSnapshot unbound = new PackDepthSeedSnapshot(true, null, null, false);
        assertTrue(unbound.requiresSynchronousDrain());
        assertFalse(unbound.hasValidTarget());

        PackDepthSeedSnapshot valid = new PackDepthSeedSnapshot(true, targets(), images(), true);
        assertTrue(valid.hasValidTarget());
        assertTrue(valid.requiresSynchronousDrain());
        assertTrue(valid.mainTargetBorrowed());
    }
}

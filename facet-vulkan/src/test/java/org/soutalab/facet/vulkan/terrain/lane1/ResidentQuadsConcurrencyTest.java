package org.soutalab.facet.vulkan.terrain.lane1;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.geometry.GeneralQuad;
import org.soutalab.facet.core.geometry.PackedAxisQuad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The cutout census runs on the frame worker every 200 frames while the game thread uploads and removes sections. It
 * walked the live slot table without the store's monitor, met a slot that had just been emptied and threw, and the
 * worker dropped the rest of that frame.
 */
class ResidentQuadsConcurrencyTest {
    private static final int SECTIONS = 64;

    private final TerrainSectionStore store = new TerrainSectionStore(new HostSlabSpace(1 << 20),
            new HostSlabSpace(1 << 20), new HostSlabSpace(1 << 16));

    @Test
    void countsTheQuadsOfTheNamedLayer() {
        upload(0, 1L);
        upload(1, 1L);

        assertEquals(new TerrainSectionStore.ResidentQuads(4L, 2L),
                this.store.residentQuads(TerrainSectionStore.LAYER_CUTOUT));
        assertEquals(new TerrainSectionStore.ResidentQuads(0L, 0L),
                this.store.residentQuads(TerrainSectionStore.LAYER_SOLID));

        this.store.remove(1, 0, 0, 2L);
        assertEquals(new TerrainSectionStore.ResidentQuads(2L, 1L),
                this.store.residentQuads(TerrainSectionStore.LAYER_CUTOUT));
    }

    @Test
    void aCountDuringUploadsAndRemovalsNeverMeetsAnEmptiedSlot() throws Exception {
        AtomicBoolean stop = new AtomicBoolean();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            while (!stop.get()) {
                this.store.residentQuads(TerrainSectionStore.LAYER_CUTOUT);
            }
        }, "census");
        worker.setUncaughtExceptionHandler((thread, error) -> failure.set(error));
        worker.start();
        try {
            long frame = 1L;
            long until = System.nanoTime() + 700_000_000L;
            while (failure.get() == null && System.nanoTime() < until) {
                for (int x = 0; x < SECTIONS; x++) {
                    upload(x, frame);
                }
                frame++;
                for (int x = 0; x < SECTIONS; x++) {
                    this.store.remove(x, 0, 0, frame);
                }
                this.store.collectCompleted(frame);
                frame++;
            }
        } finally {
            stop.set(true);
            worker.join();
        }
        assertNull(failure.get());
    }

    /** One section with two axis quads and one general quad, all cutout. */
    private void upload(int x, long frame) {
        PackedAxisQuad axis = PackedAxisQuad.of(0, 0, 0, 1, false, 1, 1, 3, 0, 0, 15, 15, 255, 0, 0, 0, 0);
        this.store.upload(x, 0, 0, new SectionGeometry(List.of(), List.of(axis, axis), List.of(),
                List.of(), List.of(new GeneralQuad(new float[12], 1, 0, 0, 0)), List.of(), new short[0]), frame);
    }
}

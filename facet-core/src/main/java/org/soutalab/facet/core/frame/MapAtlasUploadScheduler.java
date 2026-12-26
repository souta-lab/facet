package org.soutalab.facet.core.frame;

import java.util.ArrayList;
import java.util.List;

/**
 * Re-upload scheduling for the map atlas (issue #429 section 2,
 * q-facet-v040-1505): the frame-side half of {@link MapAtlasWiring}.
 *
 * <p>The pixel seat dirties slots whenever a map's {@code DynamicTexture}
 * is announced, which can happen many times between two presented frames.
 * Uploading on every announcement would re-upload the same tile repeatedly;
 * never uploading leaves the atlas stale. This scheduler is the seat that
 * decides: the map renderer calls {@link #onMapRender()} once per presented
 * map draw, and the first call in a frame drains the wiring's dirty slots
 * into one coalesced plan. A tile dirtied several times before the drain
 * appears once, at its newest version, with its pixels copied out of the
 * shared atlas buffer, so the plan stays valid even if the buffer is
 * rewritten afterwards. A tile dirtied after the drain keeps its dirty flag
 * (its version no longer matches the drained one) and is scheduled again on
 * the next frame: no update is ever dropped, and none is uploaded twice at
 * the same version.
 *
 * <p>Device-free: executing a plan (atlas texture bind and sub-image
 * upload) is the renderer seat's job; this class only decides what is due.
 */
public final class MapAtlasUploadScheduler {

    /** One coalesced tile upload due for the atlas texture. */
    public record TileUpload(int slot, int pixelX, int pixelY, int version, int[] pixels) {

        public TileUpload {
            // onMapRender() is the only producer: it copies a whole tile
            // (TILE_PIXELS x TILE_PIXELS) out of the atlas buffer for a
            // drained slot, at that slot's tile origin and drained version.
            // A directly built entry bypassed all of that and froze a
            // negative slot or origin, a misaligned origin, a version no
            // dirty slot ever carried, or a null/short pixel payload the
            // upload seat would only trip over at sub-image time. Refuse
            // by name where the entry freezes.
            if (slot < 0) {
                throw new IllegalArgumentException(
                        "MapAtlasUploadScheduler.TileUpload slot must not be negative: " + slot);
            }
            if (pixelX < 0 || pixelX % MapAtlas.TILE_PIXELS != 0) {
                throw new IllegalArgumentException(
                        "MapAtlasUploadScheduler.TileUpload pixelX must be a tile origin: "
                                + pixelX);
            }
            if (pixelY < 0 || pixelY % MapAtlas.TILE_PIXELS != 0) {
                throw new IllegalArgumentException(
                        "MapAtlasUploadScheduler.TileUpload pixelY must be a tile origin: "
                                + pixelY);
            }
            if (version < 1) {
                throw new IllegalArgumentException(
                        "MapAtlasUploadScheduler.TileUpload version must be at least 1: "
                                + version);
            }
            if (pixels == null
                    || pixels.length != MapAtlas.TILE_PIXELS * MapAtlas.TILE_PIXELS) {
                throw new IllegalArgumentException(
                        "MapAtlasUploadScheduler.TileUpload pixels must be one whole tile: "
                                + (pixels == null ? "null" : pixels.length));
            }
        }
    }

    private final MapAtlasWiring wiring;
    private long frame = Long.MIN_VALUE;
    private List<TileUpload> currentPlan = List.of();

    public MapAtlasUploadScheduler(MapAtlasWiring wiring) {
        this.wiring = wiring;
    }

    /**
     * Advances the scheduler to {@code frameIndex} and returns the tile
     * uploads due for that frame. The first call for a frame drains the
     * wiring; later calls in the same frame return the same plan without
     * draining again, so a frame with many map draws uploads each dirty
     * tile exactly once.
     */
    public synchronized List<TileUpload> onMapRender(long frameIndex) {
        if (frameIndex == frame) {
            return currentPlan;
        }
        frame = frameIndex;
        List<MapAtlasWiring.Upload> drained = wiring.drainUploads();
        if (drained.isEmpty()) {
            currentPlan = List.of();
            return currentPlan;
        }
        int[] atlasBuffer = wiring.atlasPixels();
        int stride = wiring.atlas().atlasPixels();
        List<TileUpload> plan = new ArrayList<>(drained.size());
        for (MapAtlasWiring.Upload upload : drained) {
            int[] tile = new int[MapAtlas.TILE_PIXELS * MapAtlas.TILE_PIXELS];
            for (int y = 0; y < MapAtlas.TILE_PIXELS; y++) {
                System.arraycopy(atlasBuffer, (upload.pixelY() + y) * stride + upload.pixelX(),
                        tile, y * MapAtlas.TILE_PIXELS, MapAtlas.TILE_PIXELS);
            }
            plan.add(new TileUpload(upload.slot(), upload.pixelX(), upload.pixelY(),
                    upload.version(), tile));
        }
        currentPlan = List.copyOf(plan);
        return currentPlan;
    }

    /** The plan computed for the current frame (empty before the first drain). */
    public synchronized List<TileUpload> currentPlan() {
        return currentPlan;
    }
}

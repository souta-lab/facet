package org.soutalab.facet.forge.terrain;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.zip.GZIPOutputStream;

/**
 * quickbench corpus capture (forge122 terrain instrument; landed via q-facet-v040-0198).
 *
 * <p>Purpose: record real section snapshots plus the exact face-table rows the mesher read
 * for them, in the QBC1 corpus format the game-free quickbench harness replays
 * (see {@code ~/workspace/night-queue/QUICKBENCH-2026-12-04.md}). The mesher's only inputs
 * are a {@link WorldSectionSnapshot} and a {@link BlockFaceData}, so a corpus of
 * (snapshot, rows-for-every-state-in-it) is a faithful, self-contained replay input.
 *
 * <p>Enable with {@code -Dfacet.quickbench.capture=<path>} (optionally
 * {@code -Dfacet.quickbench.captureMax=<n>}, default 64 sections). Hook point — three lines
 * in {@code FacetTerrainDriver}, immediately after the {@code ForgeSectionScanner.fill(...)}
 * success branch (where {@code snapshot}, {@code faceData}, {@code sx/sy/sz} are in scope):
 *
 * <pre>
 * if (filled) {
 *     QuickBenchCapture.offer(snapshot, faceData);
 *     ...
 * </pre>
 *
 * <p>The file is written once the section cap is reached, and again from a shutdown hook if
 * the game exits first. Capture cost is one array copy per offered section plus a deferred
 * table dump; it is a debug instrument and stays inert when the property is absent.
 */
public final class QuickBenchCapture {

    private static final int MAGIC = 0x51424331; // "QBC1"
    private static final String PATH = System.getProperty("facet.quickbench.capture");
    private static final int MAX = Integer.getInteger("facet.quickbench.captureMax", 64);
    private static final boolean ENABLED = PATH != null && !PATH.isEmpty();

    private static final List<int[]> COORDS = new ArrayList<>();
    private static final List<WorldSectionSnapshot> SNAPS = new ArrayList<>();
    private static BlockFaceData table;
    private static boolean hookInstalled;
    private static boolean written;

    private QuickBenchCapture() {
    }

    static boolean isEnabled() {
        return ENABLED;
    }

    /** Thread-safe entry from the driver's fill path. Copies the snapshot's arrays. */
    public static synchronized void offer(WorldSectionSnapshot snapshot, BlockFaceData faceData) {
        if (!ENABLED || written || SNAPS.size() >= MAX) {
            return;
        }
        if (!hookInstalled) {
            hookInstalled = true;
            Runtime.getRuntime().addShutdownHook(new Thread(QuickBenchCapture::flush, "quickbench-capture"));
        }
        table = faceData;
        WorldSectionSnapshot copy = new WorldSectionSnapshot();
        copy.fill(snapshot.sectionX(), snapshot.sectionY(), snapshot.sectionZ());
        System.arraycopy(snapshot.states(), 0, copy.states(), 0, WorldSectionSnapshot.VOLUME);
        System.arraycopy(snapshot.fluids(), 0, copy.fluids(), 0, WorldSectionSnapshot.VOLUME);
        System.arraycopy(snapshot.blockLight(), 0, copy.blockLight(), 0, WorldSectionSnapshot.VOLUME);
        System.arraycopy(snapshot.skyLight(), 0, copy.skyLight(), 0, WorldSectionSnapshot.VOLUME);
        System.arraycopy(snapshot.tintRgb(), 0, copy.tintRgb(), 0, WorldSectionSnapshot.VOLUME);
        COORDS.add(new int[]{snapshot.sectionX(), snapshot.sectionY(), snapshot.sectionZ()});
        SNAPS.add(copy);
        if (SNAPS.size() >= MAX) {
            flush();
        }
    }

    private static synchronized void flush() {
        if (written || SNAPS.isEmpty() || table == null) {
            return;
        }
        written = true;
        try {
            write();
            System.err.println("[quickbench] corpus written: " + PATH + " sections=" + SNAPS.size());
        } catch (IOException e) {
            System.err.println("[quickbench] corpus write failed: " + e);
        }
    }

    private static void write() throws IOException {
        // Every state the mesher can read during replay appears in states[] or fluids[].
        TreeSet<Integer> used = new TreeSet<>();
        for (WorldSectionSnapshot snap : SNAPS) {
            for (int v : snap.states()) {
                used.add(v);
            }
            for (int v : snap.fluids()) {
                used.add(v);
            }
        }
        int maxState = used.isEmpty() ? 0 : used.last();
        // Texture indices referenced by the dumped rows, for the sprite-rect table.
        TreeSet<Integer> textures = new TreeSet<>();
        for (int state : used) {
            for (int dir = 0; dir < 6; dir++) {
                textures.add(table.faceTexture(state, dir));
            }
            for (int q = 0; q < table.generalQuadCount(state); q++) {
                BlockFaceData.ModelQuadView view = new BlockFaceData.ModelQuadView();
                table.readGeneralQuad(state, q, view);
                textures.add(view.textureIndex);
            }
        }
        int maxTexture = textures.isEmpty() ? 0 : textures.last();
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(
                new GZIPOutputStream(new FileOutputStream(PATH))))) {
            out.writeInt(MAGIC);
            out.writeInt(maxState + 1);
            BlockFaceData.ModelQuadView view = new BlockFaceData.ModelQuadView();
            float[] rect = new float[4];
            for (int state = 0; state <= maxState; state++) {
                writeRow(out, state, view);
            }
            out.writeInt(maxTexture + 1);
            for (int t = 0; t <= maxTexture; t++) {
                out.writeBoolean(true);
                table.spriteRect(t, rect);
                for (int i = 0; i < 4; i++) {
                    out.writeFloat(rect[i]);
                }
            }
            out.writeInt(SNAPS.size());
            for (int i = 0; i < SNAPS.size(); i++) {
                int[] c = COORDS.get(i);
                out.writeInt(c[0]);
                out.writeInt(c[1]);
                out.writeInt(c[2]);
                WorldSectionSnapshot snap = SNAPS.get(i);
                for (int v : snap.states()) {
                    out.writeInt(v);
                }
                for (int v : snap.fluids()) {
                    out.writeInt(v);
                }
                out.write(snap.blockLight());
                out.write(snap.skyLight());
                for (int v : snap.tintRgb()) {
                    out.writeInt(v);
                }
            }
        }
    }

    private static void writeRow(DataOutputStream out, int state, BlockFaceData.ModelQuadView view)
            throws IOException {
        out.writeBoolean(table.isFullCube(state));
        boolean occludesAll = true;
        for (int dir = 0; dir < 6; dir++) {
            occludesAll &= table.occludes(state, dir);
        }
        out.writeBoolean(occludesAll);
        out.writeBoolean(true); // occludesSet: per-dir values follow and are authoritative
        for (int dir = 0; dir < 6; dir++) {
            out.writeBoolean(table.occludes(state, dir));
        }
        out.writeBoolean(table.cullsSameState(state));
        out.writeInt(table.sameBlockCullGroup(state));
        out.writeInt(table.liquidMaterialGroup(state));
        out.writeInt(table.layer(state));
        for (int dir = 0; dir < 6; dir++) {
            out.writeInt(table.faceTexture(state, dir));
            out.writeInt(table.faceCell(state, dir));
            out.writeInt(table.faceTintIndex(state, dir));
            out.writeInt(table.faceAlpha(state, dir));
            out.writeBoolean(table.faceEscapesToGeneral(state, dir));
            out.writeBoolean(table.isSideSolid(state, dir));
        }
        out.writeBoolean(table.isLeaves(state));
        out.writeBoolean(table.isLiquid(state));
        out.writeFloat(table.fluidHeight(state));
        out.writeBoolean(table.isFluidFullLevel(state));
        out.writeBoolean(table.noGreedyWhenPack(state));
        out.writeShort(table.mcEntityId(state));
        out.writeInt(table.lightValue(state));
        out.writeFloat(table.aoLightValue(state));
        out.writeBoolean(table.isTranslucent(state));
        int quads = table.generalQuadCount(state);
        out.writeInt(quads);
        for (int q = 0; q < quads; q++) {
            table.readGeneralQuad(state, q, view);
            for (int i = 0; i < 12; i++) {
                out.writeFloat(view.positions[i]);
            }
            out.writeInt(view.normalPacked);
            out.writeInt(view.textureIndex);
            out.writeInt(view.tintIndex);
            out.writeBoolean(view.noGreedyWhenPack);
            for (int i = 0; i < 4; i++) {
                out.writeInt(view.uvPacked[i]);
            }
            out.writeInt(view.shade);
            out.writeInt(view.alpha);
            out.writeInt(view.cullFace);
            out.writeInt(view.layerFace);
        }
    }
}

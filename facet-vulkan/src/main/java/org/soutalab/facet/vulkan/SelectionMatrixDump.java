package org.soutalab.facet.vulkan;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.function.Consumer;

import org.lwjgl.system.MemoryUtil;
import org.soutalab.facet.core.DebugProps;

/** Pairs the native selection strip and main terrain transforms in framebuffer coordinates. */
public final class SelectionMatrixDump {
    private static final boolean ENABLED = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.debug.selectionMatrixDump");
    private static final ThreadLocal<Selection> ACTIVE = new ThreadLocal<>();

    private final boolean enabled;
    private final Consumer<String> log;
    private final IdentityHashMap<VulkanDynamicMesh, Sample> pending = new IdentityHashMap<>();
    private long frame = Long.MIN_VALUE;
    private Terrain terrain;

    SelectionMatrixDump(boolean enabled, Consumer<String> log) {
        this.enabled = enabled;
        this.log = log;
    }

    public static boolean enabled() {
        return ENABLED;
    }

    /** Observe the synchronous vanilla draw, restoring an outer scope on nested draws. */
    public static void aroundSelection(int x, int y, int z, double originX, double originY, double originZ,
                                       Runnable draw) {
        if (!ENABLED) {
            draw.run();
            return;
        }
        Selection previous = ACTIVE.get();
        ACTIVE.set(new Selection(x, y, z, originX, originY, originZ));
        try {
            draw.run();
        } finally {
            if (previous == null) {
                ACTIVE.remove();
            } else {
                ACTIVE.set(previous);
            }
        }
    }

    record Selection(int x, int y, int z, double originX, double originY, double originZ) {}

    public record Viewport(int x, int y, int width, int height) {}

    record Point(float x, float y, float z) {}

    public record Terrain(float[] vp, int sectionX, int sectionY, int sectionZ,
                          float fracX, float fracY, float fracZ, Viewport viewport) {
        public Terrain {
            vp = vp.clone();
        }
    }

    record Sample(Selection selection, Point lineMin) {}

    private void enterFrame(long id) {
        if (id != frame) {
            frame = id;
            terrain = null;
            pending.clear();
        }
    }

    void noteTerrain(long id, Terrain snapshot) {
        if (enabled) {
            enterFrame(id);
            terrain = snapshot;
        }
    }

    void noteAccepted(long id, VulkanDynamicMesh mesh, long source) {
        Selection selection = enabled ? ACTIVE.get() : null;
        if (selection != null) {
            noteAccepted(id, mesh, new Sample(selection, new Point(MemoryUtil.memGetFloat(source),
                    MemoryUtil.memGetFloat(source + 4), MemoryUtil.memGetFloat(source + 8))));
        }
    }

    void noteAccepted(long id, VulkanDynamicMesh mesh, Sample sample) {
        if (enabled) {
            enterFrame(id);
            pending.put(mesh, sample);
        }
    }

    void noteDraw(long id, VulkanDynamicMesh mesh, ByteBuffer push, int x, int y, int width, int height) {
        if (!enabled) {
            return;
        }
        enterFrame(id);
        Sample sample = pending.remove(mesh);
        if (sample == null) {
            return;
        }
        if (terrain == null) {
            log.accept("[Facet] FACET_SELECTION_MATRIX_MISSING frame=" + id + " missing=terrain");
            return;
        }
        float[] lineMvp = new float[16];
        for (int i = 0; i < lineMvp.length; i++) {
            lineMvp[i] = push.getFloat(i * Float.BYTES);
        }
        log.accept(format(id, sample, lineMvp, new Viewport(x, y, width, height), terrain));
    }

    private static String format(long frame, Sample sample, float[] lineMvp, Viewport lineViewport, Terrain terrain) {
        Selection s = sample.selection();
        StringBuilder row = new StringBuilder("[Facet] FACET_SELECTION_MATRIX frame=").append(frame)
                .append(" block=(").append(s.x()).append(',').append(s.y()).append(',').append(s.z()).append(')')
                .append(" layout=column-major lineMvp=").append(Arrays.toString(lineMvp))
                .append(" terrainVp=").append(Arrays.toString(terrain.vp()))
                .append(" lineOrigin=(").append(s.originX()).append(',').append(s.originY()).append(',')
                .append(s.originZ()).append(") terrainCameraSection=(").append(terrain.sectionX()).append(',')
                .append(terrain.sectionY()).append(',').append(terrain.sectionZ())
                .append(") terrainCameraFrac=").append(tuple(terrain.fracX(), terrain.fracY(), terrain.fracZ()))
                .append(" lineViewport=").append(lineViewport).append(" terrainViewport=").append(terrain.viewport());

        // Unit-cube corners give the two transforms the same world points for a full block.
        // The terrain shader subtracts the camera from the section before adding the local corner.
        for (int corner = 0; corner < 8; corner++) {
            int dx = corner & 1;
            int dy = (corner >> 1) & 1;
            int dz = (corner >> 2) & 1;
            Point lineInput = new Point((float) (s.x() + dx - s.originX()),
                    (float) (s.y() + dy - s.originY()), (float) (s.z() + dz - s.originZ()));
            Point terrainInput = new Point(
                    relative(s.x(), dx, terrain.sectionX(), terrain.fracX()),
                    relative(s.y(), dy, terrain.sectionY(), terrain.fracY()),
                    relative(s.z(), dz, terrain.sectionZ(), terrain.fracZ()));
            Projected line = project(lineMvp, lineInput, lineViewport);
            Projected ground = project(terrain.vp(), terrainInput, terrain.viewport());
            row.append(" corner=").append(corner)
                    .append(" lineInput=").append(tuple(lineInput.x(), lineInput.y(), lineInput.z()))
                    .append(" terrainInput=").append(tuple(terrainInput.x(), terrainInput.y(), terrainInput.z()))
                    .append(" line=").append(line).append(" terrain=").append(ground)
                    .append(" deltaPx=(").append(line.windowX() - ground.windowX()).append(',')
                    .append(line.windowY() - ground.windowY()).append(')');
        }

        Point min = sample.lineMin();
        row.append(" emittedMinInput=").append(tuple(min.x(), min.y(), min.z()))
                .append(" emittedMin=").append(project(lineMvp, min, lineViewport));
        return row.toString();
    }

    private static float relative(int block, int cornerOffset, int section, float fraction) {
        return ((block >> 4) - section) * 16.0f - fraction + ((block & 15) + cornerOffset);
    }

    private static Projected project(float[] m, Point p, Viewport vp) {
        float w = component(m, p, 3);
        float x = component(m, p, 0) / w;
        float y = component(m, p, 1) / w;
        float z = component(m, p, 2) / w;
        return new Projected(w, x, y, z, vp.x() + (x + 1.0) * vp.width() * 0.5,
                vp.y() + (y + 1.0) * vp.height() * 0.5);
    }

    private static float component(float[] m, Point p, int row) {
        return m[row] * p.x() + m[row + 4] * p.y() + m[row + 8] * p.z() + m[row + 12];
    }

    private static String tuple(float x, float y, float z) {
        return "(" + x + "," + y + "," + z + ")";
    }

    private record Projected(float w, float x, float y, float z, double windowX, double windowY) {
        @Override
        public String toString() {
            return "{ndc=" + tuple(x, y, z) + ",w=" + w + ",window=(" + windowX + "," + windowY + "," + z + ")}";
        }
    }
}

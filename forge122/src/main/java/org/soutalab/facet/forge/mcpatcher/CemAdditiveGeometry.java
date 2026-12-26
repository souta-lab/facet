package org.soutalab.facet.forge.mcpatcher;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import net.minecraft.client.model.ModelBase;
import net.minecraft.client.model.ModelBox;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.client.model.PositionTextureVertex;
import net.minecraft.client.model.TexturedQuad;
import net.minecraft.util.math.Vec3d;
import org.soutalab.facet.core.cem.CemBox;
import org.soutalab.facet.core.cem.CemModelEntry;
import org.soutalab.facet.core.cem.CemPart;
import org.soutalab.facet.core.cem.CemProgram;
import org.soutalab.facet.core.cem.CemSprite;
import org.soutalab.facet.core.cem.CemState;
import org.soutalab.facet.core.cem.CemVariableType;

/**
 * Additive custom-geometry seat for CEM (issue #2767, Souta's option-1 ruling):
 * custom boxes and sprites on {@code attach=true} parts are drawn with the root
 * sheet the entity texture seat already binds for the whole model, so the draw
 * batches by that one sheet with no extra bind. Which parts draw is
 * {@link CemProgram#drawsAdditiveGeometry}'s ruling, shared with the
 * unsupported-features diagnostic: an {@code attach=false} entry is never drawn
 * additively on top of the vanilla part, and a part whose effective sheet
 * differs from the root is never drawn with the root sheet. Both stay named
 * unsupported until phase 2 (replacement semantics, per-part binding), and the
 * vanilla model renders as before for them.
 *
 * <p>Geometry rides the vanilla model tree: each drawn entry's custom part tree
 * becomes {@link ModelRenderer} children of the vanilla part renderer, built
 * once per (model, program) pair and cached, so the per-entity draw path only
 * writes the nine transform quantities per custom part (rotation point =
 * {@code tx/ty/tz}, offset = {@code ox/oy/oz}, angles = {@code rx/ry/rz} — the
 * same part-transform shape the vanilla seat writes, which the scale seat
 * builds on) and allocates nothing. A part that is not itself drawn (its own
 * sheet) still becomes an empty transform node when a submodel below it draws,
 * so the drawn child keeps its authored transform chain. When the program for
 * a model changes, or on resource reload, the added children are removed from
 * the vanilla parts again. Layer models do not receive the geometry: it is
 * attached to the main model only, as the pose propagation seat already treats
 * layers as pose followers.</p>
 *
 * <p>Boxes in {@code textureOffset} mode are vanilla {@link ModelBox} cubes
 * (including the vanilla mirror form for {@code mirrorTexture: "u"}), so their
 * UV layout is the game's own. Per-face-UV boxes and sprites rebuild the cube's
 * quads with the authored face rectangles, identifying each vanilla quad's
 * face by its plane and keeping the vanilla vertex order and UV corner
 * assignment; float dimensions are preserved by remapping the corner
 * coordinates. A face with no authored UV is collapsed to zero area (not
 * drawn). A sprite is the depth-1 extruded image of {@code cem_part.txt}: the
 * front face carries the whole authored rectangle, the back face the same
 * rectangle flipped so the image reads correctly from behind, and the side
 * faces the corresponding one-pixel edge strips.</p>
 */
public final class CemAdditiveGeometry {

    /**
     * One model's attached geometry: the program it was built for, the vanilla
     * parents and custom roots (for removal), and the flat slot/renderer table
     * the per-frame transform write walks. Renderers are weak: a custom
     * renderer holds its {@link ModelBase} strongly, so a strong value here
     * would pin the {@link WeakHashMap} key forever. The vanilla part's
     * {@code childModels} list holds each root strongly while it is attached,
     * which keeps the weak references live exactly as long as they are drawn.
     */
    record Attachment(
            WeakReference<ModelBase> model,
            CemProgram program,
            List<WeakReference<ModelRenderer>> parents,
            List<WeakReference<ModelRenderer>> roots,
            int[] slots,
            List<WeakReference<ModelRenderer>> renderers) {}

    private static final Map<ModelBase, Attachment> ATTACHED = new WeakHashMap<>();

    private CemAdditiveGeometry() {}

    /** Removes every attached geometry tree (resource reload hook). */
    public static synchronized void invalidateAll() {
        for (Attachment attachment : ATTACHED.values()) {
            detach(attachment);
        }
        ATTACHED.clear();
    }

    /**
     * Builds and attaches {@code program}'s additive geometry to {@code model}
     * when it is not already attached for this exact program instance, removing
     * any tree built for a previous program first. {@code vanillaParts} is the
     * render seat's resolved part table for the model; an entry whose vanilla
     * part does not resolve is skipped (the inert-reasons diagnostic already
     * names the missing part) without affecting the other entries.
     */
    static synchronized void ensureAttached(ModelBase model, CemProgram program,
            Map<String, WeakReference<ModelRenderer>> vanillaParts) {
        Attachment existing = ATTACHED.get(model);
        if (existing != null && existing.program() == program) {
            return;
        }
        if (existing != null) {
            detach(existing);
            ATTACHED.remove(model);
        }
        if (!program.hasAdditiveGeometry()) {
            return;
        }
        List<WeakReference<ModelRenderer>> parents = new ArrayList<>();
        List<WeakReference<ModelRenderer>> roots = new ArrayList<>();
        List<Integer> slots = new ArrayList<>();
        List<WeakReference<ModelRenderer>> renderers = new ArrayList<>();
        for (CemModelEntry entry : program.models()) {
            if (!entry.attach() || !subtreeDraws(program, entry, entry.customPart())) {
                continue;
            }
            WeakReference<ModelRenderer> ref = vanillaParts.get(entry.vanillaPart());
            ModelRenderer vanilla = ref == null ? null : ref.get();
            if (vanilla == null) {
                continue;
            }
            ModelRenderer root = buildPart(model, program, entry, entry.customPart(),
                    slots, renderers);
            vanilla.addChild(root);
            parents.add(new WeakReference<>(vanilla));
            roots.add(new WeakReference<>(root));
        }
        int[] slotTable = new int[slots.size()];
        for (int i = 0; i < slots.size(); i++) {
            slotTable[i] = slots.get(i);
        }
        // Stored even when no entry resolved, so a missing vanilla part is not
        // rebuilt (and re-skipped) on every entity every frame.
        ATTACHED.put(model, new Attachment(new WeakReference<>(model), program, parents, roots,
                slotTable, renderers));
    }

    /**
     * Writes this frame's evaluated custom-part transforms onto the attached
     * renderers. Indexed loops over the cached table: no allocation in the
     * per-entity draw path.
     */
    static synchronized void applyTransforms(ModelBase model, CemProgram program,
            CemState state) {
        Attachment attachment = ATTACHED.get(model);
        if (attachment == null || attachment.program() != program) {
            return;
        }
        int[] slots = attachment.slots();
        List<WeakReference<ModelRenderer>> renderers = attachment.renderers();
        for (int i = 0; i < slots.length; i++) {
            ModelRenderer renderer = renderers.get(i).get();
            if (renderer == null) {
                continue;
            }
            int slot = slots[i];
            renderer.rotationPointX = state.get(slot, CemVariableType.TX);
            renderer.rotationPointY = state.get(slot, CemVariableType.TY);
            renderer.rotationPointZ = state.get(slot, CemVariableType.TZ);
            renderer.offsetX = state.get(slot, CemVariableType.OX);
            renderer.offsetY = state.get(slot, CemVariableType.OY);
            renderer.offsetZ = state.get(slot, CemVariableType.OZ);
            renderer.rotateAngleX = state.get(slot, CemVariableType.RX);
            renderer.rotateAngleY = state.get(slot, CemVariableType.RY);
            renderer.rotateAngleZ = state.get(slot, CemVariableType.RZ);
        }
    }

    /** Attached root count for {@code model}, for the contract tests. */
    static synchronized int attachedRootCount(ModelBase model) {
        Attachment attachment = ATTACHED.get(model);
        return attachment == null ? 0 : attachment.roots().size();
    }

    private static void detach(Attachment attachment) {
        // The ModelRenderer constructor registers every custom part in the
        // model's boxList; removing only the childModels roots would leave
        // the custom parts registered on the vanilla model forever.
        ModelBase model = attachment.model().get();
        if (model != null) {
            for (WeakReference<ModelRenderer> ref : attachment.renderers()) {
                ModelRenderer renderer = ref.get();
                if (renderer != null) {
                    model.boxList.remove(renderer);
                }
            }
        }
        List<WeakReference<ModelRenderer>> parents = attachment.parents();
        List<WeakReference<ModelRenderer>> roots = attachment.roots();
        for (int i = 0; i < roots.size(); i++) {
            ModelRenderer parent = parents.get(i).get();
            ModelRenderer root = roots.get(i).get();
            if (parent != null && root != null && parent.childModels != null) {
                parent.childModels.remove(root);
            }
        }
    }

    private static boolean subtreeDraws(CemProgram program, CemModelEntry entry, CemPart part) {
        if (program.drawsAdditiveGeometry(entry, part)
                && (!part.boxes().isEmpty() || !part.sprites().isEmpty())) {
            return true;
        }
        for (CemPart child : part.submodels()) {
            if (subtreeDraws(program, entry, child)) {
                return true;
            }
        }
        return false;
    }

    private static ModelRenderer buildPart(ModelBase model, CemProgram program,
            CemModelEntry entry, CemPart part, List<Integer> slots,
            List<WeakReference<ModelRenderer>> renderers) {
        ModelRenderer renderer = new ModelRenderer(model, part.id());
        renderer.textureWidth = part.textureWidth();
        renderer.textureHeight = part.textureHeight();
        slots.add(part.index());
        renderers.add(new WeakReference<>(renderer));
        if (program.drawsAdditiveGeometry(entry, part)) {
            for (CemBox box : part.boxes()) {
                renderer.cubeList.add(boxCube(renderer, part, box));
            }
            for (CemSprite sprite : part.sprites()) {
                renderer.cubeList.add(spriteCube(renderer, part, sprite));
            }
        }
        for (CemPart child : part.submodels()) {
            renderer.addChild(buildPart(model, program, entry, child, slots, renderers));
        }
        return renderer;
    }

    private static ModelBox boxCube(ModelRenderer renderer, CemPart part, CemBox box) {
        if (!box.perFaceUv()) {
            ModelBox cube = new ModelBox(renderer, box.textureOffsetU(), box.textureOffsetV(),
                    box.x(), box.y(), box.z(),
                    (int) box.width(), (int) box.height(), (int) box.depth(),
                    box.sizeAdd(), box.mirrorU());
            if (box.mirrorV()) {
                flipTextureV(cube);
            }
            return cube;
        }
        CemBox.FaceUvs faces = box.faceUvs();
        float[][] rects = new float[6][];
        rects[FACE_NORTH] = rect(faces.north());
        rects[FACE_SOUTH] = rect(faces.south());
        rects[FACE_EAST] = rect(faces.east());
        rects[FACE_WEST] = rect(faces.west());
        rects[FACE_UP] = rect(faces.up());
        rects[FACE_DOWN] = rect(faces.down());
        return rebuiltCube(renderer, part, box.x(), box.y(), box.z(),
                box.width(), box.height(), box.depth(), box.sizeAdd(),
                box.mirrorU(), box.mirrorV(), rects);
    }

    private static ModelBox spriteCube(ModelRenderer renderer, CemPart part, CemSprite sprite) {
        float u = sprite.textureOffsetU();
        float v = sprite.textureOffsetV();
        float w = sprite.width();
        float h = sprite.height();
        // The authored rectangle is the image: front whole, back flipped,
        // sides the one-pixel edge strips (image left column on the entity's
        // right face, where it appears when the front is viewed).
        float[][] rects = new float[6][];
        rects[FACE_NORTH] = new float[] {u, v, u + w, v + h};
        rects[FACE_SOUTH] = new float[] {u + w, v, u, v + h};
        rects[FACE_EAST] = new float[] {u, v, u + 1.0f, v + h};
        rects[FACE_WEST] = new float[] {u + w - 1.0f, v, u + w, v + h};
        rects[FACE_UP] = new float[] {u, v, u + w, v + 1.0f};
        rects[FACE_DOWN] = new float[] {u, v + h - 1.0f, u + w, v + h};
        float depth = Math.max(1.0f, sprite.depth());
        return rebuiltCube(renderer, part, sprite.x(), sprite.y(), sprite.z(),
                w, h, depth, sprite.sizeAdd(), part.mirrorU(), part.mirrorV(), rects);
    }

    private static float[] rect(CemBox.FaceUv face) {
        return face == null ? null : new float[] {face.u1(), face.v1(), face.u2(), face.v2()};
    }

    // Model-space faces, matching the cem_part aliases: north is the front
    // (-z), south the back (+z), east the entity's right (-x), west its left
    // (+x), up the top (-y, model y grows downward), down the bottom (+y).
    private static final int FACE_NORTH = 0;
    private static final int FACE_SOUTH = 1;
    private static final int FACE_EAST = 2;
    private static final int FACE_WEST = 3;
    private static final int FACE_UP = 4;
    private static final int FACE_DOWN = 5;

    /**
     * A cube with authored per-face UV rectangles: starts from a vanilla
     * {@link ModelBox} so quad order, winding and UV corner assignment are the
     * game's own, identifies each quad's face by its plane, remaps the corner
     * coordinates onto the float dimensions (the vanilla constructor takes
     * integer dimensions), and reassigns the face rectangle. A {@code null}
     * rectangle collapses the face to zero area: authored as not drawn.
     */
    private static ModelBox rebuiltCube(ModelRenderer renderer, CemPart part,
            float x, float y, float z, float width, float height, float depth,
            float sizeAdd, boolean mirrorU, boolean mirrorV, float[][] rects) {
        ModelBox cube = new ModelBox(renderer, 0, 0, x, y, z,
                (int) width, (int) height, (int) depth, sizeAdd, false);
        TexturedQuad[] quads = quadsOf(cube);
        float minX = x - sizeAdd;
        float maxX = x + width + sizeAdd;
        float minY = y - sizeAdd;
        float maxY = y + height + sizeAdd;
        float minZ = z - sizeAdd;
        float maxZ = z + depth + sizeAdd;
        for (int i = 0; i < quads.length; i++) {
            PositionTextureVertex[] vertices = quads[i].vertexPositions;
            int face = faceOf(vertices, minX, maxX, minY, maxY, minZ, maxZ);
            PositionTextureVertex[] rebuilt = new PositionTextureVertex[vertices.length];
            for (int j = 0; j < vertices.length; j++) {
                double vx = vertices[j].vector3D.x;
                double vy = vertices[j].vector3D.y;
                double vz = vertices[j].vector3D.z;
                rebuilt[j] = new PositionTextureVertex(new Vec3d(
                        remap(vx, x - sizeAdd, x + (int) width + sizeAdd, minX, maxX),
                        remap(vy, y - sizeAdd, y + (int) height + sizeAdd, minY, maxY),
                        remap(vz, z - sizeAdd, z + (int) depth + sizeAdd, minZ, maxZ)),
                        0.0f, 0.0f);
            }
            float[] rect = face < 0 ? null : rects[face];
            if (rect == null) {
                // Not authored: collapse onto the first corner, zero area.
                for (int j = 1; j < rebuilt.length; j++) {
                    rebuilt[j] = rebuilt[0];
                }
                quads[i] = new TexturedQuad(rebuilt, 0, 0, 0, 0,
                        part.textureWidth(), part.textureHeight());
            } else {
                float u1 = mirrorU ? rect[2] : rect[0];
                float u2 = mirrorU ? rect[0] : rect[2];
                float v1 = mirrorV ? rect[3] : rect[1];
                float v2 = mirrorV ? rect[1] : rect[3];
                // The vanilla constructor takes an integer rectangle, but the
                // authored rectangle is float; build with a zero rectangle and
                // assign the exact corners in the vanilla order (u2,v1),
                // (u1,v1), (u1,v2), (u2,v2) so fractional UVs survive.
                TexturedQuad quad = new TexturedQuad(rebuilt, 0, 0, 0, 0,
                        part.textureWidth(), part.textureHeight());
                PositionTextureVertex[] corners = quad.vertexPositions;
                corners[0] = corners[0].setTexturePosition(
                        u2 / part.textureWidth(), v1 / part.textureHeight());
                corners[1] = corners[1].setTexturePosition(
                        u1 / part.textureWidth(), v1 / part.textureHeight());
                corners[2] = corners[2].setTexturePosition(
                        u1 / part.textureWidth(), v2 / part.textureHeight());
                corners[3] = corners[3].setTexturePosition(
                        u2 / part.textureWidth(), v2 / part.textureHeight());
                quads[i] = quad;
            }
        }
        return cube;
    }

    /** Which model-space face a quad lies on, by its constant plane, or -1. */
    private static int faceOf(PositionTextureVertex[] vertices,
            float minX, float maxX, float minY, float maxY, float minZ, float maxZ) {
        // The vanilla cube's integer dimensions can make a plane differ from
        // the float bound by the fractional part, so compare against the
        // quad's own extent: a face quad is constant on exactly one axis.
        double x0 = vertices[0].vector3D.x;
        double y0 = vertices[0].vector3D.y;
        double z0 = vertices[0].vector3D.z;
        boolean constX = true;
        boolean constY = true;
        boolean constZ = true;
        for (PositionTextureVertex vertex : vertices) {
            constX &= vertex.vector3D.x == x0;
            constY &= vertex.vector3D.y == y0;
            constZ &= vertex.vector3D.z == z0;
        }
        if (constZ && !constX && !constY) {
            return Math.abs(z0 - minZ) <= Math.abs(z0 - maxZ) ? FACE_NORTH : FACE_SOUTH;
        }
        if (constX && !constY && !constZ) {
            return Math.abs(x0 - minX) <= Math.abs(x0 - maxX) ? FACE_EAST : FACE_WEST;
        }
        if (constY && !constX && !constZ) {
            return Math.abs(y0 - minY) <= Math.abs(y0 - maxY) ? FACE_UP : FACE_DOWN;
        }
        return -1;
    }

    private static double remap(double value, double fromMin, double fromMax,
            double toMin, double toMax) {
        if (fromMax == fromMin) {
            return toMin;
        }
        return value <= (fromMin + fromMax) / 2.0 ? toMin : toMax;
    }

    /** Mirrors every quad's V within its own rectangle (mirrorTexture "v"). */
    private static void flipTextureV(ModelBox cube) {
        for (TexturedQuad quad : quadsOf(cube)) {
            PositionTextureVertex[] vertices = quad.vertexPositions;
            float minV = Float.POSITIVE_INFINITY;
            float maxV = Float.NEGATIVE_INFINITY;
            for (PositionTextureVertex vertex : vertices) {
                minV = Math.min(minV, vertex.texturePositionY);
                maxV = Math.max(maxV, vertex.texturePositionY);
            }
            for (int i = 0; i < vertices.length; i++) {
                vertices[i] = vertices[i].setTexturePosition(vertices[i].texturePositionX,
                        minV + maxV - vertices[i].texturePositionY);
            }
        }
    }

    private static volatile Field quadListField;

    private static TexturedQuad[] quadsOf(ModelBox box) {
        Field field = quadListField;
        if (field == null) {
            field = resolveQuadListField();
            quadListField = field;
        }
        try {
            return (TexturedQuad[]) field.get(box);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("ModelBox.quadList read failed", e);
        }
    }

    private static Field resolveQuadListField() {
        for (String name : new String[] {"quadList", "field_78254_i"}) {
            try {
                Field field = ModelBox.class.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
                // Try the next name form (dev MCP name, then production SRG name),
                // as the static block-entity harvest already does for this field.
            }
        }
        throw new IllegalStateException("ModelBox.quadList not found under any known name");
    }
}

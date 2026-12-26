package org.soutalab.facet.forge.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.Map;

import net.minecraft.client.model.ModelBox;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.client.model.ModelZombie;
import net.minecraft.client.model.PositionTextureVertex;
import net.minecraft.client.model.TexturedQuad;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.cem.CemModelParser;
import org.soutalab.facet.core.cem.CemProgram;
import org.soutalab.facet.core.cem.CemState;
import org.soutalab.facet.core.cem.CemVariableType;

/**
 * Additive CEM geometry seat (issue #2767): {@code attach=true} boxes/sprites
 * become cached {@link ModelRenderer} children of the vanilla part under the
 * root sheet, transforms are written from the evaluated state each frame, and
 * {@code attach=false} / own-texture geometry is never attached. Removal on
 * program change and on reload is part of the contract: the vanilla model
 * must return to exactly its own tree.
 */
class CemAdditiveGeometryContractTest {

    @AfterEach
    void detachAll() {
        CemAdditiveGeometry.invalidateAll();
    }

    private static Map<String, WeakReference<ModelRenderer>> parts(ModelZombie model) {
        Map<String, WeakReference<ModelRenderer>> parts = new LinkedHashMap<>();
        parts.put("head", new WeakReference<>(model.bipedHead));
        parts.put("body", new WeakReference<>(model.bipedBody));
        return parts;
    }

    private static int childCount(ModelRenderer part) {
        return part.childModels == null ? 0 : part.childModels.size();
    }

    @Test
    void attachTrueBoxesAndSpritesBecomeVanillaPartChildrenWithStateTransforms() {
        String jem = """
                { "texture": "root_sheet", "textureSize": [64, 64],
                  "models": [ { "part": "head", "id": "hat", "attach": true,
                      "translate": [0, -8, 0],
                      "boxes": [ { "coordinates": [-4, -4, -4, 8, 4, 8],
                                   "textureOffset": [0, 0] } ],
                      "sprites": [ { "coordinates": [-2, -8, 0, 4, 4, 1],
                                     "textureOffset": [32, 0] } ],
                      "submodels": [ { "id": "tip", "translate": [0, -4, 0],
                          "boxes": [ { "coordinates": [-1, -2, -1, 2, 2, 2],
                                       "textureOffset": [16, 16] } ] } ] } ] }
                """;
        CemProgram program = CemModelParser.parse("zombie", jem);
        ModelZombie model = new ModelZombie();
        int before = childCount(model.bipedHead);
        int beforeBoxList = model.boxList.size();

        CemAdditiveGeometry.ensureAttached(model, program, parts(model));
        assertEquals(1, CemAdditiveGeometry.attachedRootCount(model));
        assertEquals(before + 1, childCount(model.bipedHead));
        ModelRenderer hat = model.bipedHead.childModels.get(before);
        assertEquals(2, hat.cubeList.size(), "one box cube and one sprite cube");
        assertEquals(64, hat.textureWidth);
        assertEquals(64, hat.textureHeight);
        assertEquals(1, childCount(hat));
        ModelRenderer tip = hat.childModels.get(0);
        assertEquals(1, tip.cubeList.size());

        CemState state = program.createState();
        int hatSlot = program.models().get(0).customPart().index();
        int tipSlot = program.models().get(0).customPart().submodels().get(0).index();
        state.set(hatSlot, CemVariableType.RY, 0.5f);
        state.set(tipSlot, CemVariableType.TX, 3.0f);
        CemAdditiveGeometry.applyTransforms(model, program, state);
        assertEquals(-8.0f, hat.rotationPointY, "authored translate reaches the renderer");
        assertEquals(0.5f, hat.rotateAngleY, "animated angle reaches the renderer");
        assertEquals(3.0f, tip.rotationPointX);
        assertEquals(-4.0f, tip.rotationPointY);

        // Re-ensuring the same program instance rebuilds nothing.
        CemAdditiveGeometry.ensureAttached(model, program, parts(model));
        assertEquals(before + 1, childCount(model.bipedHead));

        CemAdditiveGeometry.invalidateAll();
        assertEquals(before, childCount(model.bipedHead),
                "reload removes the geometry tree from the vanilla part");
        assertEquals(0, CemAdditiveGeometry.attachedRootCount(model));
        assertEquals(beforeBoxList, model.boxList.size(),
                "reload also unregisters the custom parts from the model's boxList");
    }

    @Test
    void attachFalseAndOwnTextureGeometryAreNeverAttached() {
        String replace = """
                { "models": [ { "part": "head", "id": "hat", "attach": false,
                      "boxes": [ { "coordinates": [0, 0, 0, 2, 2, 2],
                                   "textureOffset": [0, 0] } ] } ] }
                """;
        ModelZombie model = new ModelZombie();
        int before = childCount(model.bipedHead);
        CemAdditiveGeometry.ensureAttached(model, CemModelParser.parse("zombie", replace),
                parts(model));
        assertEquals(0, CemAdditiveGeometry.attachedRootCount(model));
        assertEquals(before, childCount(model.bipedHead),
                "attach=false is not drawn additively on top of the vanilla part");

        String ownSheet = """
                { "texture": "root_sheet",
                  "models": [ { "part": "head", "id": "hat", "attach": true,
                      "texture": "hat_sheet",
                      "boxes": [ { "coordinates": [0, 0, 0, 2, 2, 2],
                                   "textureOffset": [0, 0] } ],
                      "submodels": [ { "id": "brim", "texture": "root_sheet",
                          "boxes": [ { "coordinates": [0, 0, 0, 4, 1, 4],
                                       "textureOffset": [0, 8] } ] } ] } ] }
                """;
        CemAdditiveGeometry.ensureAttached(model, CemModelParser.parse("zombie", ownSheet),
                parts(model));
        assertEquals(1, CemAdditiveGeometry.attachedRootCount(model));
        ModelRenderer hat = model.bipedHead.childModels.get(before);
        assertEquals(0, hat.cubeList.size(),
                "the own-texture part is an empty transform node, never drawn with the root sheet");
        assertEquals(1, hat.childModels.get(0).cubeList.size(),
                "the root-sheet submodel below it still draws");
    }

    @Test
    void programChangeDetachesThePreviousTree() {
        String jem = """
                { "models": [ { "part": "head", "id": "hat", "attach": true,
                      "boxes": [ { "coordinates": [0, 0, 0, 2, 2, 2],
                                   "textureOffset": [0, 0] } ] } ] }
                """;
        ModelZombie model = new ModelZombie();
        int before = childCount(model.bipedHead);
        CemAdditiveGeometry.ensureAttached(model, CemModelParser.parse("zombie", jem),
                parts(model));
        assertEquals(before + 1, childCount(model.bipedHead));

        String animationOnly = """
                { "models": [ { "part": "head", "id": "h", "attach": true,
                      "animations": [ { "this.ry": "head_yaw" } ] } ] }
                """;
        CemAdditiveGeometry.ensureAttached(model,
                CemModelParser.parse("zombie", animationOnly), parts(model));
        assertEquals(before, childCount(model.bipedHead),
                "a program with no additive geometry removes the previous tree");
        assertEquals(0, CemAdditiveGeometry.attachedRootCount(model));
    }

    @Test
    void perFaceUvAndSpriteRectanglesLandOnTheirFaces() throws Exception {
        String jem = """
                { "textureSize": [64, 64],
                  "models": [ { "part": "head", "id": "hat", "attach": true,
                      "boxes": [ { "coordinates": [0, 0, 0, 2.5, 2, 2],
                                   "uvNorth": [0, 0, 10, 10],
                                   "uvSouth": [20, 0, 30, 10] } ],
                      "sprites": [ { "coordinates": [0, -4, 0, 4, 4, 1],
                                     "textureOffset": [32, 16] } ] } ] }
                """;
        CemProgram program = CemModelParser.parse("zombie", jem);
        ModelZombie model = new ModelZombie();
        int before = childCount(model.bipedHead);
        int beforeBoxList = model.boxList.size();
        CemAdditiveGeometry.ensureAttached(model, program, parts(model));
        ModelRenderer hat = model.bipedHead.childModels.get(before);

        // Per-face box: the north (front, -z) quad carries the authored
        // rectangle, the south quad its own, and an unauthored face collapses.
        TexturedQuad[] boxQuads = quadsOf(hat.cubeList.get(0));
        TexturedQuad north = faceQuad(boxQuads, 2, 0.0);
        assertTrue(north != null, "north quad present");
        assertEquals(0.0f, minU(north), 1e-6f);
        assertEquals(10.0f / 64.0f, maxU(north), 1e-6f);
        assertEquals(10.0f / 64.0f, maxV(north), 1e-6f);
        TexturedQuad south = faceQuad(boxQuads, 2, 2.0);
        assertTrue(south != null, "south quad present");
        assertEquals(20.0f / 64.0f, minU(south), 1e-6f);
        assertEquals(30.0f / 64.0f, maxU(south), 1e-6f);
        boolean collapsed = false;
        for (TexturedQuad quad : boxQuads) {
            PositionTextureVertex[] v = quad.vertexPositions;
            if (v[0].vector3D.x == v[1].vector3D.x && v[0].vector3D.y == v[1].vector3D.y
                    && v[0].vector3D.z == v[1].vector3D.z) {
                collapsed = true;
            }
        }
        assertTrue(collapsed, "a face with no authored UV is not drawn");

        // Sprite: the front quad carries the whole authored image rectangle.
        TexturedQuad[] spriteQuads = quadsOf(hat.cubeList.get(1));
        TexturedQuad front = faceQuad(spriteQuads, 2, 0.0);
        assertTrue(front != null, "sprite front quad present");
        assertEquals(32.0f / 64.0f, minU(front), 1e-6f);
        assertEquals(36.0f / 64.0f, maxU(front), 1e-6f);
        assertEquals(16.0f / 64.0f, minV(front), 1e-6f);
        assertEquals(20.0f / 64.0f, maxV(front), 1e-6f);
    }

    private static TexturedQuad faceQuad(TexturedQuad[] quads, int axis, double plane) {
        for (TexturedQuad quad : quads) {
            // A face with no authored UV collapses onto one corner, so it
            // lies on every plane through that corner; it is not the face
            // being looked for.
            PositionTextureVertex first = quad.vertexPositions[0];
            boolean degenerate = true;
            for (PositionTextureVertex vertex : quad.vertexPositions) {
                degenerate &= vertex.vector3D.x == first.vector3D.x
                        && vertex.vector3D.y == first.vector3D.y
                        && vertex.vector3D.z == first.vector3D.z;
            }
            if (degenerate) {
                continue;
            }
            boolean onPlane = true;
            for (PositionTextureVertex vertex : quad.vertexPositions) {
                double value = axis == 0 ? vertex.vector3D.x
                        : axis == 1 ? vertex.vector3D.y : vertex.vector3D.z;
                onPlane &= value == plane;
            }
            if (onPlane) {
                return quad;
            }
        }
        return null;
    }

    private static float minU(TexturedQuad quad) {
        float min = Float.POSITIVE_INFINITY;
        for (PositionTextureVertex v : quad.vertexPositions) {
            min = Math.min(min, v.texturePositionX);
        }
        return min;
    }

    private static float maxU(TexturedQuad quad) {
        float max = Float.NEGATIVE_INFINITY;
        for (PositionTextureVertex v : quad.vertexPositions) {
            max = Math.max(max, v.texturePositionX);
        }
        return max;
    }

    private static float minV(TexturedQuad quad) {
        float min = Float.POSITIVE_INFINITY;
        for (PositionTextureVertex v : quad.vertexPositions) {
            min = Math.min(min, v.texturePositionY);
        }
        return min;
    }

    private static float maxV(TexturedQuad quad) {
        float max = Float.NEGATIVE_INFINITY;
        for (PositionTextureVertex v : quad.vertexPositions) {
            max = Math.max(max, v.texturePositionY);
        }
        return max;
    }

    private static TexturedQuad[] quadsOf(ModelBox box) throws Exception {
        for (String name : new String[] {"quadList", "field_78254_i"}) {
            try {
                Field field = ModelBox.class.getDeclaredField(name);
                field.setAccessible(true);
                return (TexturedQuad[]) field.get(box);
            } catch (NoSuchFieldException ignored) {
                // Dev MCP name, then production SRG name.
            }
        }
        throw new IllegalStateException("ModelBox.quadList not found");
    }
}

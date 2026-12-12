package org.soutalab.facet.forge.terrain;

import net.minecraft.util.EnumBlockRenderType;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The contract for the R-125 render-type gate of {@link ForgeBlockFaceData}: only
 * MODEL and LIQUID states record baked-model geometry in the face table.
 * ENTITYBLOCK_ANIMATED and INVISIBLE states (banner, skull, sign, chest, bed,
 * shulker box, end portal) have no block model in vanilla 1.12.2 and are drawn only
 * by their tile-entity renderers, but the model lookup answers the missing baked
 * model for them, so ungated recording filled the terrain pool with missing-model
 * quads carrying the missing sprite (the XA exhibit banners and skulls presented as
 * checkerboard). The built table's real rows need a live game, so - like the other
 * forge wiring pins - the fillRow wiring is pinned by source shape; the live proof
 * rides the post-landing XA reshoot leg (presentedGeneral must lose tex=29).
 * <p>
 * Structural pin per AGENTS.md: the fillRow gate placement is a code-shape
 * contract inside a live-game build, so that assertion stays source-form;
 * the gate predicate itself executes exhaustively below.
 */
class ForgeBlockFaceDataRenderTypeTest {

    @Test
    void modelStatesRecordGeometry() {
        assertTrue(ForgeBlockFaceData.recordsGeometry(EnumBlockRenderType.MODEL));
    }

    @Test
    void liquidStatesRecordGeometry() {
        assertTrue(ForgeBlockFaceData.recordsGeometry(EnumBlockRenderType.LIQUID));
    }

    @Test
    void entityBlockAnimatedStatesRecordNoGeometry() {
        assertFalse(ForgeBlockFaceData.recordsGeometry(EnumBlockRenderType.ENTITYBLOCK_ANIMATED));
    }

    @Test
    void invisibleStatesRecordNoGeometry() {
        assertFalse(ForgeBlockFaceData.recordsGeometry(EnumBlockRenderType.INVISIBLE));
    }

    @Test
    void exactlyModelAndLiquidRecordGeometry() {
        int recording = 0;
        for (EnumBlockRenderType type : EnumBlockRenderType.values()) {
            boolean expected = type == EnumBlockRenderType.MODEL
                    || type == EnumBlockRenderType.LIQUID;
            assertEquals(expected, ForgeBlockFaceData.recordsGeometry(type),
                    "recordsGeometry(" + type + ")");
            if (ForgeBlockFaceData.recordsGeometry(type)) {
                recording++;
            }
        }
        assertEquals(2, recording, "exactly two render types record geometry");
        assertFalse(ForgeBlockFaceData.recordsGeometry(null),
                "a missing render type records no geometry");
    }

    @Test
    void fillRowGatesShapeRecordingOnTheRenderType() throws IOException {
        String source = read("forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java");
        int gate = source.indexOf("!recordsGeometry(state.getRenderType())");
        int fullCubeShape = source.indexOf("if (t.fullCube[id]) {", gate);
        int generalShape = source.indexOf("List<BakedQuad> all = new ArrayList<>();", gate);
        assertTrue(gate >= 0, "fillRow consults recordsGeometry on the state's render type");
        assertTrue(fullCubeShape > gate, "the gate precedes the full-cube shape recording");
        assertTrue(generalShape > gate, "the gate precedes the general pool recording");
    }

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
    }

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

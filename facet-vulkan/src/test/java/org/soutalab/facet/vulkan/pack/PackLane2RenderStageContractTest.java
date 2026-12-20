package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.Lane2CaptureLedger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Contract for the Lane 2 windows' per-draw renderStage patch (diagnosis
 * T1-2): the ordinal written into a draw's uniform slice is the
 * MC_RENDER_STAGE_* value of the captured input - ENTITIES for entity and
 * model draws, BLOCK_ENTITIES for block-entity and TESR draws, the hand split
 * on the input's own translucency, and for a sky input the sub-stage the
 * capture seat read for it (render-stage subdivision, EXE-08): SUNSET / SUN /
 * MOON / STARS / VOID carry their own stages, and a sky input outside every
 * sub-section - the dome and the horizon plane - reports the plain SKY stage.
 * The numbers are the pack compiler's define table (FacetPackCompiler's
 * {@code renderStages}, whose SUN / MOON entries FacetPackCompilerTest pins
 * independently); a drift in either table fails one of the two tests.
 */
class PackLane2RenderStageContractTest {

    private static Lane2CaptureLedger.Input input(Lane2CaptureLedger.InputKind kind,
                                                  boolean translucent,
                                                  Lane2CaptureLedger.SkySubStage skySubStage) {
        return new Lane2CaptureLedger.Input(1L, kind, translucent, false,
                0, 0, 0, 0, false, skySubStage, false);
    }

    @Test
    void inputKindsMapToTheirStageOrdinals() {
        assertEquals(11, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.ENTITY, false,
                        Lane2CaptureLedger.SkySubStage.NONE)));
        assertEquals(11, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.MODEL, false,
                        Lane2CaptureLedger.SkySubStage.NONE)));
        assertEquals(12, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.BLOCK_ENTITY, false,
                        Lane2CaptureLedger.SkySubStage.NONE)));
        assertEquals(12, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.TESR, false,
                        Lane2CaptureLedger.SkySubStage.NONE)));
        // The beacon beam (issue #429) is a TESR draw and the define table
        // has no beacon-specific stage, so it reports BLOCK_ENTITIES too.
        assertEquals(12, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.BEACON_BEAM, false,
                        Lane2CaptureLedger.SkySubStage.NONE)));
        assertEquals(19, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.PARTICLE, false,
                        Lane2CaptureLedger.SkySubStage.NONE)));
        assertEquals(16, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.HAND, false,
                        Lane2CaptureLedger.SkySubStage.NONE)));
        assertEquals(23, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.HAND, true,
                        Lane2CaptureLedger.SkySubStage.NONE)));
        assertEquals(20, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.CLOUD, false,
                        Lane2CaptureLedger.SkySubStage.NONE)));
        assertEquals(21, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.WEATHER, false,
                        Lane2CaptureLedger.SkySubStage.NONE)));
        // BH10-2: the world-pass tails carry their phases' own ordinals from
        // the same table the kinds above follow (Iris WorldRenderingPhase).
        assertEquals(13, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.DESTROY, false,
                        Lane2CaptureLedger.SkySubStage.NONE)));
        assertEquals(22, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.WORLD_BORDER, false,
                        Lane2CaptureLedger.SkySubStage.NONE)));
        // The entity-pass overlays report the stages their draws belong to:
        // glint, eyes and item renders are entity-pass draws (ENTITIES), while
        // the glowing outline pass carries the table's own OUTLINE stage.
        assertEquals(11, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.ARMOR_GLINT, false,
                        Lane2CaptureLedger.SkySubStage.NONE)));
        assertEquals(11, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.SPIDER_EYES, false,
                        Lane2CaptureLedger.SkySubStage.NONE)));
        assertEquals(11, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.ITEM, false,
                        Lane2CaptureLedger.SkySubStage.NONE)));
        assertEquals(14, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.ENTITY_GLOWING, false,
                        Lane2CaptureLedger.SkySubStage.NONE)));
        assertEquals(0, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.OTHER, false,
                        Lane2CaptureLedger.SkySubStage.NONE)));
    }

    @Test
    void skySubStagesMapToTheirStageOrdinals() {
        // The dome and the horizon plane: no sub-section, the plain SKY stage.
        assertEquals(1, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.SKY, false,
                        Lane2CaptureLedger.SkySubStage.NONE)));
        assertEquals(2, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.SKY, false,
                        Lane2CaptureLedger.SkySubStage.SUNSET)));
        assertEquals(4, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.SKY, false,
                        Lane2CaptureLedger.SkySubStage.SUN)));
        assertEquals(5, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.SKY, false,
                        Lane2CaptureLedger.SkySubStage.MOON)));
        assertEquals(6, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.SKY, false,
                        Lane2CaptureLedger.SkySubStage.STARS)));
        assertEquals(7, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.SKY, false,
                        Lane2CaptureLedger.SkySubStage.VOID)));
    }

    @Test
    void aSubStageOnANonSkyInputDoesNotMoveItsStage() {
        // The capture seat only reads a sub-stage for sky inputs, but the
        // mapping itself must not let the fact leak across kinds either: the
        // kind decides, the sub-stage only subdivides SKY.
        assertEquals(11, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.ENTITY, false,
                        Lane2CaptureLedger.SkySubStage.SUN)));
        assertEquals(20, PackLane2Windows.renderStageOrdinal(
                input(Lane2CaptureLedger.InputKind.CLOUD, false,
                        Lane2CaptureLedger.SkySubStage.VOID)));
    }
}

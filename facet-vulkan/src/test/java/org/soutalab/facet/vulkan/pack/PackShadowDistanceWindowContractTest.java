package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.Lane2CaptureLedger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The entity half of issue #442: the pack's {@code entityShadowDistanceMul}
 * reaches the shadow window as a resolved cull distance (base shadow
 * distance x multiplier) and gates entity casters there.
 *
 * <ul>
 *   <li>The distance fact is the captured model view's translation length -
 *       the smallest fact the capture already carries, so no ledger change
 *       was needed.</li>
 *   <li>The gate is exact: strictly beyond is culled, exactly at the gate is
 *       kept, and a negative gate (the multiplier's neutral value) never
 *       culls - the undeclared state behaves exactly as before the fix.</li>
 *   <li>Only the entity caster family is gated; water in particular is not
 *       an entity caster and keeps casting at any distance.</li>
 *   <li>A culled caster is consumed in the ledger under its own reason,
 *       {@code DISTANCE_CULLED}, beside the directive-disabled pattern.</li>
 * </ul>
 *
 * The window seat sits inside Vulkan recording, so its wiring is pinned at
 * the source seams in the idiom of {@link PackLane2WindowUniformContractTest};
 * the gate math, the multiplier resolution and the caster-kind table are
 * executed directly. Only the recording-seat wiring remains a structural
 * pin, per AGENTS.md.
 */
class PackShadowDistanceWindowContractTest {

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        String text = Files.isRegularFile(direct)
                ? Files.readString(direct)
                : Files.readString(Path.of("facet-vulkan").resolve(direct));
        return text.replace("\r\n", "\n");
    }

    /** A column-major model view whose translation sits at (x, y, z). */
    private static float[] modelViewAt(double x, double y, double z) {
        float[] modelView = new float[16];
        modelView[0] = 1.0f;
        modelView[5] = 1.0f;
        modelView[10] = 1.0f;
        modelView[15] = 1.0f;
        modelView[12] = (float) x;
        modelView[13] = (float) y;
        modelView[14] = (float) z;
        return modelView;
    }

    // ------------------------------------------------------------ distance fact

    @Test
    void modelViewDistanceIsTheTranslationLength() {
        assertEquals(5.0f, PackLane2Windows.modelViewDistance(modelViewAt(3, 4, 0)), 1.0e-6f);
        assertEquals(12.0f, PackLane2Windows.modelViewDistance(modelViewAt(0, 0, -12)), 1.0e-6f);
        assertEquals(0.0f, PackLane2Windows.modelViewDistance(modelViewAt(0, 0, 0)), 1.0e-6f);
    }

    @Test
    void modelViewDistanceIsAbsentWithoutAMatrix() {
        assertEquals(-1.0f, PackLane2Windows.modelViewDistance(null));
        assertEquals(-1.0f, PackLane2Windows.modelViewDistance(new float[12]));
    }

    // ------------------------------------------------------------ gate math

    @Test
    void gateCullsStrictlyBeyondAndKeepsTheBoundary() {
        float[] atFive = modelViewAt(3, 4, 0);
        assertFalse(PackLane2Windows.shadowDistanceCulled(atFive, 5.0f),
                "a caster exactly at the gate distance is kept");
        assertTrue(PackLane2Windows.shadowDistanceCulled(atFive, 4.9f),
                "a caster beyond the gate distance is culled");
        assertFalse(PackLane2Windows.shadowDistanceCulled(atFive, 160.0f));
    }

    @Test
    void neutralGateAndMissingFactNeverCull() {
        float[] far = modelViewAt(0, 0, -10_000);
        assertFalse(PackLane2Windows.shadowDistanceCulled(far, -1.0f),
                "the neutral multiplier installs no gate, however far the caster");
        assertFalse(PackLane2Windows.shadowDistanceCulled(null, 1.0f),
                "a caster without a captured model view is drawn, not guessed at");
    }

    // ------------------------------------------------------------ gated kinds

    @Test
    void entityCastersAreExactlyTheEntityFamily() {
        assertTrue(PackLane2Windows.isEntityCaster(Lane2CaptureLedger.InputKind.ENTITY));
        assertTrue(PackLane2Windows.isEntityCaster(Lane2CaptureLedger.InputKind.MODEL));
        assertTrue(PackLane2Windows.isEntityCaster(Lane2CaptureLedger.InputKind.BLOCK_ENTITY));
        assertTrue(PackLane2Windows.isEntityCaster(Lane2CaptureLedger.InputKind.TESR));
        // A world item render is an entity-family draw: the entity shadow
        // distance applies to it like to the stack's own entity.
        assertTrue(PackLane2Windows.isEntityCaster(Lane2CaptureLedger.InputKind.ITEM));
        assertFalse(PackLane2Windows.isEntityCaster(Lane2CaptureLedger.InputKind.WATER),
                "water is a terrain-side caster, never entity-distance gated");
        assertFalse(PackLane2Windows.isEntityCaster(Lane2CaptureLedger.InputKind.SKY));
        assertFalse(PackLane2Windows.isEntityCaster(Lane2CaptureLedger.InputKind.HAND));
        assertFalse(PackLane2Windows.isEntityCaster(Lane2CaptureLedger.InputKind.PARTICLE));
    }

    @Test
    void distanceCulledIsItsOwnLedgerReason() {
        assertEquals("DISTANCE_CULLED",
                Lane2CaptureLedger.SkipReason.DISTANCE_CULLED.name());
    }

    @Test
    void everyInputKindIsClassifiedExactlyOnce() {
        java.util.Set<Lane2CaptureLedger.InputKind> gated = java.util.EnumSet.of(
                Lane2CaptureLedger.InputKind.ENTITY, Lane2CaptureLedger.InputKind.MODEL,
                Lane2CaptureLedger.InputKind.BLOCK_ENTITY, Lane2CaptureLedger.InputKind.TESR,
                Lane2CaptureLedger.InputKind.ITEM);
        for (Lane2CaptureLedger.InputKind kind : Lane2CaptureLedger.InputKind.values()) {
            assertEquals(gated.contains(kind), PackLane2Windows.isEntityCaster(kind),
                    kind + " classification");
        }
    }

    @Test
    void gateEdgesZeroShortMatrixAndExactDiagonal() {
        assertTrue(PackLane2Windows.shadowDistanceCulled(modelViewAt(1, 0, 0), 0.0f),
                "a zero gate culls anything off the eye");
        assertFalse(PackLane2Windows.shadowDistanceCulled(modelViewAt(0, 0, 0), 0.0f),
                "a caster at the eye is exactly at a zero gate and kept");
        float[] fifteen = new float[15];
        fifteen[12] = 6.0f;
        fifteen[13] = 8.0f;
        assertEquals(10.0f, PackLane2Windows.modelViewDistance(fifteen), 1.0e-6f,
                "a 15-element matrix still carries the translation column");
        assertFalse(PackLane2Windows.shadowDistanceCulled(fifteen, 10.0f));
        assertTrue(PackLane2Windows.shadowDistanceCulled(fifteen, 9.99f));
        assertEquals(-1.0f, PackLane2Windows.modelViewDistance(new float[14]));
    }

    @Test
    void entityMultiplierResolvesAgainstTheBaseDistance() {
        var neutral = shadowPass(1.0f);
        assertEquals(-1.0f, neutral.entityCullDistance(160.0f),
                "the neutral multiplier installs no gate");
        assertEquals(80.0f, shadowPass(0.5f).entityCullDistance(160.0f), 1.0e-6f);
        assertEquals(320.0f, shadowPass(2.0f).entityCullDistance(160.0f), 1.0e-6f);
        assertEquals(0.0f, shadowPass(0.0f).entityCullDistance(160.0f), 1.0e-6f,
                "a declared zero multiplier is a real zero gate, not the neutral state");
        // The resolved gate feeds the window predicate unchanged.
        float resolved = shadowPass(0.5f).entityCullDistance(10.0f);
        assertTrue(PackLane2Windows.shadowDistanceCulled(modelViewAt(0, 0, -6), resolved));
        assertFalse(PackLane2Windows.shadowDistanceCulled(modelViewAt(0, 0, -5), resolved));
    }

    private static org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass.ShadowPass
            shadowPass(float entityMul) {
        return new org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass.ShadowPass(
                "shadow", java.util.List.of(), java.util.List.of(), java.util.List.of(),
                org.soutalab.facet.core.shader.PackExecutionPlan.BarrierSpec.NONE,
                true, true, -1.0f, false, entityMul);
    }

    // ------------------------------------------------------------ wiring pins

    @Test
    void shadowWindowConsumesDistanceCulledCasters() throws IOException {
        String windows = source("org/soutalab/facet/vulkan/pack/PackLane2Windows.java");
        assertTrue(windows.contains(
                        "consumeSkippedShadow(input.id(),\n"
                                + "                        Lane2CaptureLedger.SkipReason.DISTANCE_CULLED)"),
                "a distance-culled caster is consumed as skipped, never drawn and never lost");
        assertTrue(windows.contains("float shadowEntityCullDistance"),
                "the bind carries the frame's resolved entity cull distance");
    }

    @Test
    void executorResolvesTheDistanceFromTheShadowPass() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertTrue(executor.contains("shadowPass.entityCullDistance(env.shadowDistance())"),
                "the executor resolves the plan's multiplier against the base shadow distance");
        assertTrue(executor.contains("windows.bind(this, slot, env, shadowEntities, shadowBlockEntities, shadowPlayer,\n"
                        + "                    shadowEntityCullDistance,"),
                "the resolved distance rides the unified window bind");
    }
}

package org.soutalab.facet.shader.shaderpack;

import com.google.common.collect.ImmutableList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Shadow scalar directives must not install values the shadow camera and
 * extent consumers cannot use: a non-positive or oversized resolution, a
 * fov outside (0, 180), or a non-finite / non-positive distance or plane
 * used to flow straight into the projection and the shadow extent. An
 * invalid declaration keeps the current value (the default, or an earlier
 * valid declaration) instead of replacing it. The documented zero states
 * stay valid: {@code voxelDistance = 0} is the undeclared safe-zone radius
 * and {@code shadowIntervalSize = 0} is snapping off, and the distance
 * multipliers keep their finite gate-off values.
 */
class PackShadowScalarValidationContractTest {

    private static PackShadowDirectives feed(Path tempDir, String... programSources) {
        IncludeGraph graph = new IncludeGraph(tempDir, ImmutableList.of());
        ShaderProperties properties = new ShaderProperties("", new ShaderPackOptions(graph, Map.of()),
                List.of(), () -> false);
        PackShadowDirectives shadow = new PackShadowDirectives(properties);
        DispatchingDirectiveHolder holder = new DispatchingDirectiveHolder();
        shadow.acceptDirectives(holder);
        for (String source : programSources) {
            holder.processCommentDirectives(source);
            for (ConstDirectiveParser.ConstDirective directive : ConstDirectiveParser.findDirectives(source)) {
                holder.processDirective(directive);
            }
        }
        return shadow;
    }

    @Test
    void validScalarsApply(@TempDir Path tempDir) {
        PackShadowDirectives shadow = feed(tempDir, """
                /* SHADOWRES:16384 */
                const float shadowMapFov = 90.0;
                const float shadowDistance = 128.0;
                const float shadowNearPlane = 0.1;
                const float shadowFarPlane = 512.0;
                const float shadowIntervalSize = 4.0;
                const float voxelDistance = 32.0;
                const float entityShadowDistanceMul = 0.25;
                const float shadowDistanceRenderMul = 0.5;
                """);

        assertEquals(16384, shadow.getResolution());
        assertEquals(90.0f, shadow.getFov());
        assertEquals(128.0f, shadow.getDistance());
        assertEquals(0.1f, shadow.getNearPlane());
        assertEquals(512.0f, shadow.getFarPlane());
        assertEquals(4.0f, shadow.getIntervalSize());
        assertEquals(32.0f, shadow.getVoxelDistance());
        assertEquals(0.25f, shadow.getEntityShadowDistanceMul());
        assertEquals(0.5f, shadow.getDistanceRenderMul());
        assertTrue(shadow.isDistanceRenderMulExplicit());
    }

    @Test
    void invalidResolutionKeepsDefault(@TempDir Path tempDir) {
        for (String source : List.of(
                "const int shadowMapResolution = 0;\n",
                "const int shadowMapResolution = -2048;\n",
                "const int shadowMapResolution = 16385;\n",
                "const int shadowMapResolution = 2147483647;\n",
                "/* SHADOWRES:-5 */\n",
                "/* SHADOWRES:100000 */\n")) {
            assertEquals(1024, feed(tempDir, source).getResolution(), source);
        }
    }

    @Test
    void invalidFovKeepsUnset(@TempDir Path tempDir) {
        for (String source : List.of(
                "const float shadowMapFov = 0.0;\n",
                "const float shadowMapFov = 180.0;\n",
                "const float shadowMapFov = -45.0;\n",
                "const float shadowMapFov = NaN;\n",
                "const float shadowMapFov = Infinity;\n",
                "/* SHADOWFOV:270 */\n",
                "/* SHADOWFOV:NaN */\n")) {
            assertNull(feed(tempDir, source).getFov(), source);
        }
    }

    @Test
    void invalidDistanceAndPlanesKeepDefaults(@TempDir Path tempDir) {
        for (String value : List.of("0.0", "-1.0", "NaN", "Infinity", "-Infinity", "1e999")) {
            PackShadowDirectives shadow = feed(tempDir,
                    "const float shadowDistance = " + value + ";\n"
                            + "const float shadowNearPlane = " + value + ";\n"
                            + "const float shadowFarPlane = " + value + ";\n");
            assertEquals(160.0f, shadow.getDistance(), value);
            assertEquals(0.05f, shadow.getNearPlane(), value);
            assertEquals(256.0f, shadow.getFarPlane(), value);
        }
        assertEquals(160.0f, feed(tempDir, "/* SHADOWHPL:-10 */\n").getDistance());
        assertEquals(160.0f, feed(tempDir, "/* SHADOWHPL:NaN */\n").getDistance());
    }

    @Test
    void invalidIntervalAndVoxelKeepDefaultsButZeroApplies(@TempDir Path tempDir) {
        for (String value : List.of("-1.0", "NaN", "Infinity")) {
            PackShadowDirectives shadow = feed(tempDir,
                    "const float shadowIntervalSize = " + value + ";\n"
                            + "const float voxelDistance = " + value + ";\n");
            assertEquals(2.0f, shadow.getIntervalSize(), value);
            assertEquals(0.0f, shadow.getVoxelDistance(), value);
        }

        PackShadowDirectives zeroed = feed(tempDir,
                "const float shadowIntervalSize = 4.0;\nconst float voxelDistance = 32.0;\n",
                "const float shadowIntervalSize = 0.0;\nconst float voxelDistance = 0.0;\n");
        assertEquals(0.0f, zeroed.getIntervalSize(), "zero interval is snapping off");
        assertEquals(0.0f, zeroed.getVoxelDistance(), "zero voxel distance is no safe zone");
    }

    @Test
    void nonFiniteMultipliersKeepDefaultsAndFiniteGateOffApplies(@TempDir Path tempDir) {
        for (String value : List.of("NaN", "Infinity", "-Infinity")) {
            PackShadowDirectives shadow = feed(tempDir,
                    "const float entityShadowDistanceMul = " + value + ";\n"
                            + "const float shadowDistanceRenderMul = " + value + ";\n");
            assertEquals(1.0f, shadow.getEntityShadowDistanceMul(), value);
            assertEquals(-1.0f, shadow.getDistanceRenderMul(), value);
            assertFalse(shadow.isDistanceRenderMulExplicit(), value);
        }

        PackShadowDirectives gateOff = feed(tempDir,
                "const float shadowDistanceRenderMul = -1.0;\n");
        assertEquals(-1.0f, gateOff.getDistanceRenderMul());
        assertTrue(gateOff.isDistanceRenderMulExplicit(),
                "a finite declared gate-off multiplier is still a declaration");
    }

    @Test
    void invalidDeclarationKeepsEarlierValidValue(@TempDir Path tempDir) {
        PackShadowDirectives shadow = feed(tempDir,
                "const int shadowMapResolution = 2048;\n"
                        + "const float shadowMapFov = 60.0;\n"
                        + "const float shadowDistance = 96.0;\n",
                "const int shadowMapResolution = -1;\n"
                        + "const float shadowMapFov = 999.0;\n"
                        + "const float shadowDistance = NaN;\n");

        assertEquals(2048, shadow.getResolution());
        assertEquals(60.0f, shadow.getFov());
        assertEquals(96.0f, shadow.getDistance());
    }
}

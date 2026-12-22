package org.soutalab.facet.shader.shaderpack;

import com.google.common.collect.ImmutableList;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.simple.SimpleLogger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.shader.ShaderLogger;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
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
 * and {@code shadowIntervalSize = 0} is snapping off, and the terrain
 * multiplier keeps its finite gate-off value, while a negative
 *
 * <p>A rejection also warns only once per directive name, as documented:
 * every program source in a pack feeds the same holder, so a shared include
 * repeating one invalid declaration must not repeat the warning per program.
 * entity multiplier is refused (its off state is the neutral 1.0).
 *
 * <p>A rejection also warns only once per directive name, as documented:
 * every program source in a pack feeds the same holder, so a shared include
 * repeating one invalid declaration must not repeat the warning per program.
 *
 * <p>The near/far planes are also a pair: a declaration that would make
 * far <= near against the current pair is refused the same way, so the
 * shadow projection never gets an inverted or degenerate depth range.
 */
class PackShadowScalarValidationContractTest {

    private static PackShadowDirectives feed(Path tempDir, String... programSources) {
        IncludeGraph graph = new IncludeGraph(tempDir, ImmutableList.of());
        ShaderProperties properties = new ShaderProperties("", new ShaderPackOptions(graph, Map.of()),
                List.of(), () -> false);
        PackShadowDirectives shadow = new PackShadowDirectives(properties);
        feedInto(shadow, programSources);
        return shadow;
    }

    private static void feedInto(PackShadowDirectives shadow, String... programSources) {
        DispatchingDirectiveHolder holder = new DispatchingDirectiveHolder();
        shadow.acceptDirectives(holder);
        for (String source : programSources) {
            holder.processCommentDirectives(source);
            for (ConstDirectiveParser.ConstDirective directive : ConstDirectiveParser.findDirectives(source)) {
                holder.processDirective(directive);
            }
        }
    }

    /**
     * The test classpath carries log4j-api only, so {@code FacetShader} is a
     * {@link SimpleLogger} writing to a stream captured at creation; point it
     * at a buffer for the duration and count the warning lines it emits.
     */
    private static String captureWarnings(Runnable action) {
        assertTrue(ShaderLogger.LOGGER instanceof SimpleLogger,
                "test classpath is log4j-api only, so the shader logger is a SimpleLogger");
        SimpleLogger logger = (SimpleLogger) ShaderLogger.LOGGER;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        Level originalLevel = logger.getLevel();
        logger.setStream(new PrintStream(captured, true, StandardCharsets.UTF_8));
        // SimpleLogger defaults to ERROR, which would swallow the warnings
        // under test; the game runs with a real log4j core at WARN.
        logger.setLevel(Level.WARN);
        try {
            action.run();
        } finally {
            logger.setLevel(originalLevel);
            logger.setStream(System.err);
        }
        return captured.toString(StandardCharsets.UTF_8);
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        for (int index = text.indexOf(needle); index >= 0; index = text.indexOf(needle, index + 1)) {
            count++;
        }
        return count;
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
    void tinyDistanceWithInfiniteOrthoScaleKeepsCurrent(@TempDir Path tempDir) {
        // The ortho shadow projection's scale is 1 / shadowDistance; a
        // positive finite distance below ~2.9e-39 makes that scale
        // Infinity, so the declaration is refused like the other unusable
        // scalars instead of installing a non-finite projection.
        assertEquals(160.0f, feed(tempDir,
                "const float shadowDistance = 1e-39;\n").getDistance());
        assertEquals(160.0f, feed(tempDir,
                "/* SHADOWHPL:1e-39 */\n").getDistance());
        // A tiny distance whose scale stays finite still applies.
        assertEquals(1.0e-30f, feed(tempDir,
                "const float shadowDistance = 1e-30;\n").getDistance());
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
    void negativeEntityMultiplierKeepsCurrentButZeroAndWideningApply(@TempDir Path tempDir) {
        // Issue #3074: unlike shadowDistanceRenderMul, whose finite negative
        // value is a gate-off declaration, the entity multiplier's off state
        // is its neutral 1.0, so a negative declaration is refused and keeps
        // the current value. Zero (cull-all) and widening above 1 still apply.
        for (String value : List.of("-0.5", "-1.0")) {
            PackShadowDirectives shadow = feed(tempDir,
                    "const float entityShadowDistanceMul = " + value + ";\n");
            assertEquals(1.0f, shadow.getEntityShadowDistanceMul(), value);
        }

        PackShadowDirectives kept = feed(tempDir,
                "const float entityShadowDistanceMul = 0.25;\n",
                "const float entityShadowDistanceMul = -0.5;\n");
        assertEquals(0.25f, kept.getEntityShadowDistanceMul(),
                "a refused declaration keeps the earlier valid value");

        assertEquals(0.0f, feed(tempDir,
                "const float entityShadowDistanceMul = 0.0;\n").getEntityShadowDistanceMul());
        assertEquals(2.0f, feed(tempDir,
                "const float entityShadowDistanceMul = 2.0;\n").getEntityShadowDistanceMul());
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

    @Test
    void repeatedInvalidDeclarationWarnsOncePerName(@TempDir Path tempDir) {
        PackShadowDirectives shadow = feed(tempDir, "const float shadowDistance = 96.0;\n");
        String[] repeatedDistance = new String[30];
        Arrays.fill(repeatedDistance, "const float shadowDistance = -1.0;\n");

        String warnings = captureWarnings(() -> {
            // One shared include repeated by every program in the pack.
            feedInto(shadow, repeatedDistance);
            // A distinct invalid name still gets its own first warning.
            feedInto(shadow,
                    "const float shadowNearPlane = -1.0;\n",
                    "const float shadowNearPlane = -2.0;\n",
                    "const int shadowcolor0Format = NOT_A_FORMAT;\n",
                    "const int shadowcolor0Format = NOT_A_FORMAT;\n");
            // A copy carries the spent warnings instead of re-warning.
            feedInto(new PackShadowDirectives(shadow), repeatedDistance);
            // Valid neighbours still apply and warn about nothing.
            feedInto(shadow, "const float shadowFarPlane = 512.0;\n");
        });

        assertEquals(1, occurrences(warnings, "Dropping shadow directive 'shadowDistance'"),
                "30 programs repeating one invalid declaration warn once, not per program");
        assertEquals(1, occurrences(warnings, "Dropping shadow directive 'shadowNearPlane'"),
                "a distinct invalid name still warns once");
        assertEquals(1, occurrences(warnings, "specified for shadowcolor0Format"),
                "an unrecognized shadowcolor format warns once per buffer name");
        assertEquals(96.0f, shadow.getDistance(), "the earlier valid value is kept");
        assertEquals(0.05f, shadow.getNearPlane());
        assertEquals(512.0f, shadow.getFarPlane(), "a valid neighbour still applies");
    }

    @Test
    void validDeclarationsWarnAboutNothing(@TempDir Path tempDir) {
        PackShadowDirectives shadow = feed(tempDir);

        String warnings = captureWarnings(() -> feedInto(shadow,
                "const float shadowDistance = 96.0;\n",
                "const float shadowDistance = 128.0;\n",
                "const int shadowcolor0Format = RGBA16F;\n"));

        assertEquals(0, occurrences(warnings, "Dropping shadow directive"));
        assertEquals(0, occurrences(warnings, "Unrecognized internal texture format"));
        assertEquals(128.0f, shadow.getDistance());
    }

    @Test
    void invertedPlanePairKeepsCurrentPairInEitherOrder(@TempDir Path tempDir) {
        // Issue #3115: each plane is positive and finite on its own, but
        // together they invert the shadow depth range. The declaration
        // that would invert the current pair is dropped, whichever side
        // of the pair it names and whichever order the pack declares in.
        PackShadowDirectives nearFirst = feed(tempDir,
                "const float shadowNearPlane = 100.0;\n",
                "const float shadowFarPlane = 10.0;\n");
        assertEquals(100.0f, nearFirst.getNearPlane());
        assertEquals(256.0f, nearFirst.getFarPlane(),
                "far below the current near keeps the current far");

        PackShadowDirectives farFirst = feed(tempDir,
                "const float shadowFarPlane = 10.0;\n",
                "const float shadowNearPlane = 100.0;\n");
        assertEquals(0.05f, farFirst.getNearPlane(),
                "near above the current far keeps the current near");
        assertEquals(10.0f, farFirst.getFarPlane());

        PackShadowDirectives nearPastDefaultFar = feed(tempDir,
                "const float shadowNearPlane = 300.0;\n");
        assertEquals(0.05f, nearPastDefaultFar.getNearPlane());
        assertEquals(256.0f, nearPastDefaultFar.getFarPlane());
    }

    @Test
    void equalPlanesAreRefusedAsDegenerate(@TempDir Path tempDir) {
        PackShadowDirectives nearEqualsFar = feed(tempDir,
                "const float shadowNearPlane = 256.0;\n");
        assertEquals(0.05f, nearEqualsFar.getNearPlane());
        assertEquals(256.0f, nearEqualsFar.getFarPlane());

        PackShadowDirectives farEqualsNear = feed(tempDir,
                "const float shadowNearPlane = 10.0;\n",
                "const float shadowFarPlane = 10.0;\n");
        assertEquals(10.0f, farEqualsNear.getNearPlane());
        assertEquals(256.0f, farEqualsNear.getFarPlane());
    }

    @Test
    void validPlanePairAndLaterRecoveryApply(@TempDir Path tempDir) {
        // Raising both planes past the default far applies when the far
        // plane is declared first; a refused declaration does not poison
        // the pair, so a later valid declaration still installs.
        PackShadowDirectives raised = feed(tempDir,
                "const float shadowFarPlane = 512.0;\n",
                "const float shadowNearPlane = 300.0;\n");
        assertEquals(300.0f, raised.getNearPlane());
        assertEquals(512.0f, raised.getFarPlane());

        PackShadowDirectives recovered = feed(tempDir,
                "const float shadowNearPlane = 100.0;\n",
                "const float shadowFarPlane = 10.0;\n",
                "const float shadowFarPlane = 512.0;\n");
        assertEquals(100.0f, recovered.getNearPlane());
        assertEquals(512.0f, recovered.getFarPlane());

        PackShadowDirectives copy = new PackShadowDirectives(recovered);
        assertEquals(100.0f, copy.getNearPlane());
        assertEquals(512.0f, copy.getFarPlane());
    }

    @Test
    void invertedPairRejectionWarnsOncePerName(@TempDir Path tempDir) {
        PackShadowDirectives shadow = feed(tempDir,
                "const float shadowNearPlane = 100.0;\n");

        String warnings = captureWarnings(() -> {
            // The same inverting declaration repeated by every program.
            feedInto(shadow,
                    "const float shadowFarPlane = 10.0;\n",
                    "const float shadowFarPlane = 10.0;\n",
                    "const float shadowFarPlane = 10.0;\n");
            // A copy carries the spent warning instead of re-warning.
            feedInto(new PackShadowDirectives(shadow),
                    "const float shadowFarPlane = 10.0;\n");
        });

        assertEquals(1, occurrences(warnings, "Dropping shadow directive 'shadowFarPlane'"),
                "one warning per directive name, not per program");
        assertEquals(100.0f, shadow.getNearPlane());
        assertEquals(256.0f, shadow.getFarPlane());
    }

}

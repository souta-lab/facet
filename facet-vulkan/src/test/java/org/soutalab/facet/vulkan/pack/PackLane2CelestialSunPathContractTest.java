package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.Lane2CaptureLedger;
import org.soutalab.facet.core.shader.PackMatrixMath;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Item 6-kei (q-1113): a pack's {@code sunPathRotation} must tilt the
 * captured celestial quads (sun, moon, stars) by the same rotation it
 * tilts the pack's sunVec, or the vanilla sun quad and the pack's glare
 * separate - BSL's -40 degrees drew two suns in the leg1088c frame. The
 * tilt is the Iris bracket insertion {@code RotY(-90) * RotZ(spr) *
 * RotX(celestial)} expressed as a world-space pre-multiply on the captured
 * bracket, rebased through the frame view at replay.
 */
class PackLane2CelestialSunPathContractTest {

    private static final float[] IDENTITY = {
            1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};

    private static Lane2CaptureLedger.Input sky(Lane2CaptureLedger.SkySubStage stage) {
        return new Lane2CaptureLedger.Input(1L, Lane2CaptureLedger.InputKind.SKY,
                false, true, 0, 4, 0, 0, true, stage, false);
    }

    /** Column-major rotation about X / Y / Z, degrees (right-handed). */
    private static float[] rot(char axis, double degrees) {
        double rad = Math.toRadians(degrees);
        float cos = (float) Math.cos(rad);
        float sin = (float) Math.sin(rad);
        float[] m = IDENTITY.clone();
        switch (axis) {
            case 'X' -> { m[5] = cos; m[6] = sin; m[9] = -sin; m[10] = cos; }
            case 'Y' -> { m[0] = cos; m[2] = -sin; m[8] = sin; m[10] = cos; }
            case 'Z' -> { m[0] = cos; m[1] = sin; m[4] = -sin; m[5] = cos; }
            default -> throw new IllegalArgumentException();
        }
        return m;
    }

    private static float[] mul(float[] a, float[] b) {
        float[] out = new float[16];
        PackMatrixMath.multiply(a, b, out);
        return out;
    }

    /** Direction a matrix carries (0,1,0) to: its second column. */
    private static float[] up(float[] m) {
        return new float[]{m[4], m[5], m[6]};
    }

    @Test
    void onlyBodyDrawsAreTilted() {
        assertTrue(PackLane2Windows.celestialBody(sky(Lane2CaptureLedger.SkySubStage.SUN)));
        assertTrue(PackLane2Windows.celestialBody(sky(Lane2CaptureLedger.SkySubStage.MOON)));
        assertTrue(PackLane2Windows.celestialBody(sky(Lane2CaptureLedger.SkySubStage.STARS)));
        assertFalse(PackLane2Windows.celestialBody(sky(Lane2CaptureLedger.SkySubStage.NONE)));
        assertFalse(PackLane2Windows.celestialBody(sky(Lane2CaptureLedger.SkySubStage.SUNSET)));
        assertFalse(PackLane2Windows.celestialBody(sky(Lane2CaptureLedger.SkySubStage.VOID)));
    }

    @Test
    void tiltedBracketMatchesFeederSunDirection() {
        // Noon (celestial 0) and a mid-afternoon angle, BSL's -40 degrees.
        for (double celestialDegrees : new double[]{0.0, 45.0, 180.0}) {
            float[] capturedBracket = mul(rot('Y', -90), rot('X', celestialDegrees));
            float[] tilt = new float[16];
            PackLane2Windows.celestialTilt(-40.0f, tilt, new float[16], new float[16]);
            float[] tilted = mul(tilt, capturedBracket);
            // The feeder's sunDirectionWorld: RotY(-90) * RotZ(spr) * RotX(celestial).
            float[] feeder = mul(mul(rot('Y', -90), rot('Z', -40)), rot('X', celestialDegrees));
            float[] actual = up(tilted);
            float[] expected = up(feeder);
            for (int i = 0; i < 3; i++) {
                assertEquals(expected[i], actual[i], 1.0e-6f,
                        "sun direction diverges from the feeder at celestial "
                                + celestialDegrees);
            }
            // And it really moved off the untilted bracket (noon: zenith).
            if (celestialDegrees == 0.0) {
                assertEquals(1.0f, up(capturedBracket)[1], 1.0e-6f);
                assertTrue(actual[1] < 0.9f, "the -40 degree tilt did not move the sun");
            }
        }
    }

    @Test
    void zeroRotationIsIdentity() {
        float[] tilt = new float[16];
        PackLane2Windows.celestialTilt(0.0f, tilt, new float[16], new float[16]);
        for (int i = 0; i < 16; i++) {
            assertEquals(IDENTITY[i], tilt[i], 1.0e-6f);
        }
    }

    @Test
    void rebaseComposesOncePerFrameAndSettlesUnavailable() {
        PackLane2Windows windows = new PackLane2Windows(new Lane2CaptureSession(1L));
        float[] first = windows.composeCelestialRebase(IDENTITY, IDENTITY, -40.0f);
        float[] second = windows.composeCelestialRebase(IDENTITY, IDENTITY, 10.0f);
        assertSame(first, second, "the celestial rebase recomposed inside one frame");
        assertEquals(1, windows.celestialRebaseComputations());

        PackLane2Windows undeclared = new PackLane2Windows(new Lane2CaptureSession(1L));
        assertNull(undeclared.composeCelestialRebase(null, IDENTITY, -40.0f));
        assertNull(undeclared.composeCelestialRebase(IDENTITY, IDENTITY, -40.0f),
                "an unavailable frame must stay un-tilted, not retry per draw");
        assertEquals(1, undeclared.celestialRebaseComputations());
    }

    @Test
    void executorBindsThePackSunPathRotation() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertTrue(executor.contains("pack.frameState().sunPathRotation"),
                "the executor does not hand the pack's sunPathRotation to the windows");
        String windows = source("org/soutalab/facet/vulkan/pack/PackLane2Windows.java");
        assertTrue(windows.contains("celestialBody(input) && sunPathRotationDegrees != 0.0f"),
                "the per-draw patch does not gate the tilt on body draws");
    }

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        if (Files.exists(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Path.of("facet-vulkan/src/main/java").resolve(relative));
    }
}

package org.soutalab.facet.forge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Test;

/**
 * The feed seat of diagnosis T0-4a, pinned at the source seams: the frame-state
 * feed must NOT run at the world pass head (where the GL matrices still hold the
 * previous frame's 2D GUI state) and MUST run from the camera setup's return,
 * armed by the head so it fires exactly once per pass. The behavioural half -
 * that the matrices sampled there are the frame's 3D perspective pair - is a
 * fixture-leg matter; what the offline suite pins is that the call sits at the
 * seat the diagnosis named and nowhere else (structural pin: the seat's shape
 * is the contract, per AGENTS.md). The feeder's pure derivations the feed
 * runs are executed directly below.
 */
class PackFeedSeatPinTest {

    private static final String ACCESS =
            "forge122/src/main/java/org/soutalab/facet/forge/ui/ShaderPackAccess.java";
    private static final String MIXIN =
            "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/EntityRendererMixin.java";

    private static String source(String repoRelative) throws Exception {
        return Files.readString(findRepoFile(repoRelative, "../" + repoRelative))
                .replace("\r\n", "\n");
    }

    /** The body of one method: from its declaration marker to the next marker. */
    private static String bodyBetween(String text, String startMarker, String endMarker) {
        int start = text.indexOf(startMarker);
        assertTrue(start >= 0, "marker not found: " + startMarker);
        int end = text.indexOf(endMarker, start + startMarker.length());
        assertTrue(end > start, "end marker not found after: " + startMarker);
        return text.substring(start, end);
    }

    @Test
    void thePassHeadArmsTheFeedButDoesNotRunIt() throws Exception {
        String access = source(ACCESS);
        String head = bodyBetween(access,
                "public static void onWorldPassBegin", "public static void onCameraSetupComplete");
        assertFalse(head.contains("ShaderFrameStateFeeder.fill("),
                "the world pass head feeds the frame state again: at the head the GL "
                        + "matrices are still the previous frame's GUI state (T0-4a)");
        assertTrue(head.contains("passFeedPending = true"),
                "the head no longer arms the deferred feed");
        assertTrue(head.contains("refreshShadowConstants("),
                "the head no longer refreshes the pack's shadow constants on the frame state");
    }

    @Test
    void theCameraSetupHookRunsTheFeed() throws Exception {
        String access = source(ACCESS);
        String hook = bodyBetween(access,
                "public static void onCameraSetupComplete", "private static void refreshShadowConstants");
        assertTrue(hook.contains("ShaderFrameStateFeeder.fill("),
                "the camera-setup hook does not run the frame-state feed");
        assertTrue(hook.contains("passFeedPending"),
                "the camera-setup hook does not consume the armed feed flag");
    }

    @Test
    void theMixinFeedsAtTheCameraSetupReturn() throws Exception {
        String mixin = source(MIXIN);
        String hook = bodyBetween(mixin,
                "The pack's frame-state feed seat", "facet$seedMirrorAtCameraSetup");
        assertTrue(hook.contains("func_78479_a"),
                "the feed hook is not anchored on setupCameraTransform (func_78479_a)");
        assertTrue(hook.contains("RETURN"),
                "the feed hook does not sit at the camera setup's return");
        assertTrue(hook.contains("onCameraSetupComplete"),
                "the feed hook does not call the access seat's camera-setup hook");
    }


    @Test
    void theFeedersAngleDerivationsFollowThePackConvention() {
        // Noon/midnight anchors: game celestial 0/0.5 -> pack scalar 0.25/0.75.
        assertEquals(0.25f, ShaderFrameStateFeeder.packScalarAngle(0.0f), 1e-6f);
        assertEquals(0.75f, ShaderFrameStateFeeder.packScalarAngle(0.5f), 1e-6f);
        assertEquals(0.0f, ShaderFrameStateFeeder.packScalarAngle(0.75f), 1e-6f,
                "the scalar wraps into [0, 1)");
        for (float celestial = -1.0f; celestial <= 2.0f; celestial += 0.05f) {
            float scalar = ShaderFrameStateFeeder.packScalarAngle(celestial);
            assertTrue(scalar >= 0.0f && scalar < 1.0f, "scalar in [0,1): " + scalar);
            float shadow = ShaderFrameStateFeeder.packShadowAngle(scalar);
            assertTrue(shadow >= 0.0f && shadow < 0.5f, "shadow angle in [0,0.5): " + shadow);
        }
        assertEquals(0.25f, ShaderFrameStateFeeder.packShadowAngle(0.25f), 1e-6f,
                "by day the shadow body is the sun: scalar unchanged");
        assertEquals(0.25f, ShaderFrameStateFeeder.packShadowAngle(0.75f), 1e-6f,
                "by night the moon folds the second half cycle back");
    }

    @Test
    void theFeedersSunDirectionIsAUnitVectorWithNoonAtTheZenith() {
        org.joml.Vector3f noon = ShaderFrameStateFeeder.sunDirectionWorld(0.0f, 0.0f);
        assertEquals(1.0f, noon.length(), 1e-5f);
        assertEquals(1.0f, noon.y, 1e-5f, "celestial 0 is noon: sun at the zenith");
        org.joml.Vector3f midnight = ShaderFrameStateFeeder.sunDirectionWorld(0.5f, 0.0f);
        assertEquals(-1.0f, midnight.y, 1e-5f);
        org.joml.Vector3f shadow = ShaderFrameStateFeeder.shadowLightDirectionWorld(0.5f, 0.0f);
        assertTrue(shadow.y >= 0.0f, "the shadow body is always the one above the horizon");
        for (float celestial = 0.0f; celestial < 1.0f; celestial += 0.05f) {
            assertEquals(1.0f,
                    ShaderFrameStateFeeder.sunDirectionWorld(celestial, 25.0f).length(), 1e-5f,
                    "sun-path rotation keeps the direction a unit vector");
        }
    }

    @Test
    void theFeedersSmoothingHalvesTheGapEveryHalfLife() {
        assertEquals(0.5f, ShaderFrameStateFeeder.smoothHalfLife(0.0f, 1.0f, 2.0f, 2.0f, 2.0f),
                1e-6f, "one half-life of frame time closes half the gap");
        assertEquals(0.75f, ShaderFrameStateFeeder.smoothHalfLife(0.0f, 1.0f, 4.0f, 2.0f, 2.0f),
                1e-6f);
        assertEquals(1.0f, ShaderFrameStateFeeder.smoothHalfLife(0.0f, 1.0f, 1.0f, 0.0f, 2.0f),
                0.0f, "a non-positive half-life snaps to the target");
        assertEquals(0.25f, ShaderFrameStateFeeder.smoothHalfLife(0.25f, 1.0f, 0.0f, 2.0f, 2.0f),
                0.0f, "a non-positive frame time changes nothing");
        assertEquals(0.25f,
                ShaderFrameStateFeeder.smoothHalfLife(0.25f, Float.NaN, 1.0f, 2.0f, 2.0f), 0.0f,
                "a non-finite target never poisons the smoothed value");
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path findRepoFile(String repoRelative, String moduleRelative) {
        for (String candidate : new String[] {repoRelative, moduleRelative, "../" + repoRelative}) {
            Path path = Paths.get(candidate);
            if (Files.exists(path)) {
                return path;
            }
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }
}

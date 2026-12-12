package org.soutalab.facet.forge;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The player-mood supply: 1.12.2 computes no mood value (the darkness signal
 * is spent on the cave ambience sound alone), so the feeder reproduces the
 * modern game's mood algorithm - the value {@code LocalPlayer.getCurrentMood}
 * tracks and Iris feeds {@code playerMood} from - one tick at a time. The
 * pure step is pinned behaviourally here; the feed seat (the assignment
 * inside the per-frame player block, from the tracker rather than the state
 * field's constant 0) is pinned at the source seam. Structural pin per AGENTS.md:
 * the assignment seat inside the per-frame player block cannot execute without a
 * live Minecraft/World, so that one assertion stays source-form; everything else
 * here executes {@code moodStep} directly.
 */
class ShaderFrameStateFeederMoodTest {

    private static final float EPS = 1e-6f;

    @Test
    void fullDarknessClimbsOneSixThousandthPerTick() {
        assertEquals(1.0f / 6000.0f, ShaderFrameStateFeeder.moodStep(0.0f, 0, 0), EPS);
        // 6000 ticks of full darkness is the climb to the top.
        float mood = 0.0f;
        for (int i = 0; i < 5999; i++) {
            mood = ShaderFrameStateFeeder.moodStep(mood, 0, 0);
        }
        assertTrue(mood > 0.99f && mood < 1.0f, "5999 dark ticks sit just below the top: " + mood);
        // The step that would cross 1.0 wraps to 0 (the cave-sound moment).
        assertEquals(0.0f, ShaderFrameStateFeeder.moodStep(0.99995f, 0, 0), EPS);
    }

    @Test
    void blockLightOneIsTheNeutralPoint() {
        assertEquals(0.5f, ShaderFrameStateFeeder.moodStep(0.5f, 0, 1), EPS);
        // Brighter block light bleeds the mood off slowly.
        assertEquals(0.5f - 14.0f / 6000.0f, ShaderFrameStateFeeder.moodStep(0.5f, 0, 15), EPS);
    }

    @Test
    void anySkylightDominatesAndPullsDownProportionally() {
        assertEquals(0.5f - 0.015f, ShaderFrameStateFeeder.moodStep(0.5f, 15, 0), EPS);
        assertEquals(0.5f - (7.0f / 15.0f) * 0.015f, ShaderFrameStateFeeder.moodStep(0.5f, 7, 0), EPS);
        // Even a single skylight level wins over a pitch-dark block light.
        assertEquals(0.5f - (1.0f / 15.0f) * 0.015f, ShaderFrameStateFeeder.moodStep(0.5f, 1, 0), EPS);
    }

    @Test
    void theMoodNeverDropsBelowZero() {
        assertEquals(0.0f, ShaderFrameStateFeeder.moodStep(0.001f, 15, 15), EPS);
        assertEquals(0.0f, ShaderFrameStateFeeder.moodStep(0.0f, 15, 0), EPS);
    }

    @Test
    void everyLightCombinationStaysInsideTheUnitRange() {
        for (int sky = 0; sky <= 15; sky++) {
            for (int block = 0; block <= 15; block++) {
                for (float mood : new float[] {0.0f, 0.25f, 0.5f, 0.9999f}) {
                    float next = ShaderFrameStateFeeder.moodStep(mood, sky, block);
                    assertTrue(next >= 0.0f && next < 1.0f,
                            "moodStep(" + mood + ", " + sky + ", " + block + ") = " + next);
                }
            }
        }
    }

    @Test
    void brighterLightNeverRaisesTheMoodAndDarkerNeverLowersItFaster() {
        // Monotonic in both axes: more sky or more block light never yields a higher mood.
        for (int sky = 0; sky < 15; sky++) {
            assertTrue(ShaderFrameStateFeeder.moodStep(0.5f, sky + 1, 0)
                    <= ShaderFrameStateFeeder.moodStep(0.5f, sky, 0));
        }
        for (int block = 0; block < 15; block++) {
            assertTrue(ShaderFrameStateFeeder.moodStep(0.5f, 0, block + 1)
                    <= ShaderFrameStateFeeder.moodStep(0.5f, 0, block));
        }
        // Only pitch darkness climbs; block light 1 is neutral and anything brighter falls.
        assertTrue(ShaderFrameStateFeeder.moodStep(0.5f, 0, 0) > 0.5f);
        assertTrue(ShaderFrameStateFeeder.moodStep(0.5f, 0, 2) < 0.5f);
    }

    @Test
    void theWrapFiresExactlyAtTheTopAndOnlyFromDarkness() {
        assertEquals(0.0f, ShaderFrameStateFeeder.moodStep(1.0f - 0.5f / 6000.0f, 0, 0), EPS);
        // Just below the wrap threshold the climb continues instead of resetting.
        float below = 1.0f - 2.0f / 6000.0f;
        assertEquals(below + 1.0f / 6000.0f, ShaderFrameStateFeeder.moodStep(below, 0, 0), EPS);
        // Light at the top pulls down; it never wraps.
        assertTrue(ShaderFrameStateFeeder.moodStep(0.9999f, 15, 15) > 0.9f);
    }

    @Test
    void theFeederAssignsTheTrackedMoodInsideThePlayerBlock() throws Exception {
        String feeder = Files.readString(findRepoFile(
                        "forge122/src/main/java/org/soutalab/facet/forge/ShaderFrameStateFeeder.java"))
                .replace("\r\n", "\n");
        assertTrue(feeder.contains("state.playerMood = advancePlayerMood(mc, world);"),
                "the frame state's playerMood is not assigned from the mood tracker:"
                        + " the UBO slot keeps the constant 0");
        assertTrue(feeder.contains("world.getLightFor(EnumSkyBlock.SKY, sample)")
                        && feeder.contains("world.getLightFor(EnumSkyBlock.BLOCK, sample)"),
                "the tracker does not sample the world's sky/block light");
    }

    private static Path findRepoFile(String repoRelative) {
        for (String candidate : new String[] {repoRelative, "../" + repoRelative}) {
            Path path = Paths.get(candidate);
            if (Files.exists(path)) {
                return path;
            }
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }
}

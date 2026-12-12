package org.soutalab.facet.impl.font;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The player-facing font settings of issue #1179: the supersample request and the
 * magnification-filter request the settings screen pushes into the atlas. What is
 * pinned here is the pure choice surface - a request can lower the automatic factor
 * freely and raise it only within the atlas budget, the filter request's three-way
 * ruling over the raster-following AUTO behaviour PR #1278 landed, and the reload
 * gate's comparison that keeps a settings change from being skipped by the
 * unchanged-packs early return in {@code AtlasTexture.loadTexture}.
 */
class FacetFontAtlasSettingsTest {

    @Test
    void autoRequestDefersToTheAutomaticChoice() {
        // 0 is AUTO: every atlas size prices exactly as the two-argument choice does.
        for (int[] size : new int[][] {{1280, 1152}, {2048, 2176}, {3840, 3968}, {4096, 4224}}) {
            assertEquals(FacetFontAtlas.chooseSupersample(size[0], size[1]),
                    FacetFontAtlas.chooseSupersample(size[0], size[1], 0),
                    "AUTO must not move the automatic factor at " + size[0] + "x" + size[1]);
        }
    }

    @Test
    void requestLowersTheFactorFreely() {
        // The vanilla page set supersamples by 4 automatically; X1 and X2 hold it down.
        assertEquals(1, FacetFontAtlas.chooseSupersample(1280, 1152, 1));
        assertEquals(2, FacetFontAtlas.chooseSupersample(1280, 1152, 2));
        // Asking for exactly the automatic factor changes nothing.
        assertEquals(4, FacetFontAtlas.chooseSupersample(1280, 1152, 4));
    }

    @Test
    void requestRaisesOnlyWithinTheAtlasBudget() {
        // The full unicode page set (3840x3968) fits 2x but not 4x (edge cap), so an
        // X4 request lands on 2x instead of overflowing the atlas.
        assertEquals(2, FacetFontAtlas.chooseSupersample(3840, 3968, 4));
        // An HD pack (4096x4224) fits no factor past 1 whatever is requested: its
        // texels are already there, and the request cannot overflow the atlas.
        assertEquals(1, FacetFontAtlas.chooseSupersample(4096, 4224, 2));
        assertEquals(1, FacetFontAtlas.chooseSupersample(4096, 4224, 4));
    }

    @Test
    void autoFilterKeepsThePr1278Behaviour() {
        // AUTO is the two-argument ruling, value for value.
        assertFalse(FacetFontAtlas.atlasLinearFilter(1, false,
                FacetFontAtlas.FontFilterRequest.AUTO));
        assertTrue(FacetFontAtlas.atlasLinearFilter(1, true,
                FacetFontAtlas.FontFilterRequest.AUTO));
        assertTrue(FacetFontAtlas.atlasLinearFilter(2, false,
                FacetFontAtlas.FontFilterRequest.AUTO));
        assertTrue(FacetFontAtlas.atlasLinearFilter(4, false,
                FacetFontAtlas.FontFilterRequest.AUTO));
    }

    @Test
    void sharpAndSmoothRuleOverFactorAndPack() {
        // SHARP is nearest even where AUTO would go linear: supersampled raster,
        // and a pack that asked for linear.
        assertFalse(FacetFontAtlas.atlasLinearFilter(4, false,
                FacetFontAtlas.FontFilterRequest.SHARP));
        assertFalse(FacetFontAtlas.atlasLinearFilter(1, true,
                FacetFontAtlas.FontFilterRequest.SHARP));
        // SMOOTH is linear even at factor 1 with no pack request - the exact case
        // AUTO keeps nearest.
        assertTrue(FacetFontAtlas.atlasLinearFilter(1, false,
                FacetFontAtlas.FontFilterRequest.SMOOTH));
    }

    @Test
    void reloadGateComparesBuiltAgainstPushedSettings() {
        assertFalse(FacetFontAtlas.fontSettingsReloadNeeded(0,
                FacetFontAtlas.FontFilterRequest.AUTO,
                0, FacetFontAtlas.FontFilterRequest.AUTO, "", ""));
        assertFalse(FacetFontAtlas.fontSettingsReloadNeeded(2,
                FacetFontAtlas.FontFilterRequest.SHARP,
                2, FacetFontAtlas.FontFilterRequest.SHARP, "", ""));
        // Either dial moving re-opens the gate; neither comparison is by name.
        assertTrue(FacetFontAtlas.fontSettingsReloadNeeded(0,
                FacetFontAtlas.FontFilterRequest.AUTO,
                4, FacetFontAtlas.FontFilterRequest.AUTO, "", ""));
        assertTrue(FacetFontAtlas.fontSettingsReloadNeeded(0,
                FacetFontAtlas.FontFilterRequest.AUTO,
                0, FacetFontAtlas.FontFilterRequest.SMOOTH, "", ""));
    }

    @Test
    void reloadGateReopensOnACustomFontChange() {
        // Setting, changing and clearing the custom font file each re-open the gate,
        // with the dials unmoved (issue #1319).
        assertTrue(FacetFontAtlas.fontSettingsReloadNeeded(0,
                FacetFontAtlas.FontFilterRequest.AUTO,
                0, FacetFontAtlas.FontFilterRequest.AUTO, "", "fonts/A.ttf"));
        assertTrue(FacetFontAtlas.fontSettingsReloadNeeded(0,
                FacetFontAtlas.FontFilterRequest.AUTO,
                0, FacetFontAtlas.FontFilterRequest.AUTO, "fonts/A.ttf", "fonts/B.ttf"));
        assertTrue(FacetFontAtlas.fontSettingsReloadNeeded(0,
                FacetFontAtlas.FontFilterRequest.AUTO,
                0, FacetFontAtlas.FontFilterRequest.AUTO, "fonts/A.ttf", ""));
        assertFalse(FacetFontAtlas.fontSettingsReloadNeeded(0,
                FacetFontAtlas.FontFilterRequest.AUTO,
                0, FacetFontAtlas.FontFilterRequest.AUTO, "fonts/A.ttf", "fonts/A.ttf"));
        // A null path is the built-in spelling, equal to "" on either side.
        assertFalse(FacetFontAtlas.fontSettingsReloadNeeded(0,
                FacetFontAtlas.FontFilterRequest.AUTO,
                0, FacetFontAtlas.FontFilterRequest.AUTO, null, ""));
        assertFalse(FacetFontAtlas.fontSettingsReloadNeeded(0,
                FacetFontAtlas.FontFilterRequest.AUTO,
                0, FacetFontAtlas.FontFilterRequest.AUTO, "", null));
    }

    @Test
    void pushedOverridesRoundTripThroughTheSeats() {
        int savedFactor = FacetFontAtlas.supersampleOverride();
        FacetFontAtlas.FontFilterRequest savedFilter = FacetFontAtlas.filterOverride();
        String savedFontFile = FacetFontAtlas.customFontFile();
        try {
            FacetFontAtlas.setSupersampleOverride(2);
            FacetFontAtlas.setFilterOverride(FacetFontAtlas.FontFilterRequest.SMOOTH);
            FacetFontAtlas.setCustomFontFile("fonts/Example.ttf");
            assertEquals(2, FacetFontAtlas.supersampleOverride());
            assertEquals(FacetFontAtlas.FontFilterRequest.SMOOTH,
                    FacetFontAtlas.filterOverride());
            assertEquals("fonts/Example.ttf", FacetFontAtlas.customFontFile());
            // A null filter push is AUTO, never a null the upload switch would meet.
            FacetFontAtlas.setFilterOverride(null);
            assertEquals(FacetFontAtlas.FontFilterRequest.AUTO,
                    FacetFontAtlas.filterOverride());
            // A null font file push is the built-in raster, spelled "".
            FacetFontAtlas.setCustomFontFile(null);
            assertEquals("", FacetFontAtlas.customFontFile());
        } finally {
            FacetFontAtlas.setSupersampleOverride(savedFactor);
            FacetFontAtlas.setFilterOverride(savedFilter);
            FacetFontAtlas.setCustomFontFile(savedFontFile);
        }
    }
}

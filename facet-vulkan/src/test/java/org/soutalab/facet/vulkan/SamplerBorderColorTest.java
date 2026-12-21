package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #2760's mapping contract, split by feature state: a recorded
 * {@code GL_TEXTURE_BORDER_COLOR} resolves to the custom sampler border colour only
 * when the device was created with {@code VK_EXT_custom_border_color}; without the
 * feature the same colour keeps the disclosed transparent-black fallback and says so;
 * and transparent black itself - GL's initial value - resolves to the historical
 * configuration in both states, so no unrecorded texture's sampler changes.
 */
class SamplerBorderColorTest {

    @Test
    void transparentBlackResolvesToTheHistoricalConfigurationInBothFeatureStates() {
        for (boolean featureEnabled : new boolean[] {true, false}) {
            SamplerBorderColor.Resolved resolved =
                    SamplerBorderColor.resolve(0.0f, 0.0f, 0.0f, 0.0f, featureEnabled);
            assertEquals(SamplerBorderColor.VK_BORDER_COLOR_FLOAT_TRANSPARENT_BLACK,
                    resolved.borderColor());
            assertFalse(resolved.custom(),
                    "transparent black needs no pNext chain in either feature state");
            assertFalse(resolved.wantedButUnsupported(),
                    "transparent black asked for nothing, so nothing went unserved");
        }
    }

    @Test
    void nonBlackColourIsCustomWhenTheFeatureIsEnabled() {
        SamplerBorderColor.Resolved white = SamplerBorderColor.resolve(1.0f, 1.0f, 1.0f, 1.0f, true);
        assertEquals(SamplerBorderColor.VK_BORDER_COLOR_FLOAT_CUSTOM_EXT, white.borderColor());
        assertTrue(white.custom());
        assertEquals(1.0f, white.red());
        assertEquals(1.0f, white.green());
        assertEquals(1.0f, white.blue());
        assertEquals(1.0f, white.alpha());
        assertFalse(white.wantedButUnsupported());

        SamplerBorderColor.Resolved partial =
                SamplerBorderColor.resolve(0.25f, 0.5f, 0.75f, 0.0f, true);
        assertTrue(partial.custom(),
                "any non-zero component is a colour transparent black cannot serve");
        assertEquals(0.25f, partial.red());
        assertEquals(0.5f, partial.green());
        assertEquals(0.75f, partial.blue());
        assertEquals(0.0f, partial.alpha());
    }

    @Test
    void nonBlackColourFallsBackDisclosedWhenTheFeatureIsAbsent() {
        SamplerBorderColor.Resolved white =
                SamplerBorderColor.resolve(1.0f, 1.0f, 1.0f, 1.0f, false);
        assertEquals(SamplerBorderColor.VK_BORDER_COLOR_FLOAT_TRANSPARENT_BLACK,
                white.borderColor(),
                "without the feature the sampler keeps the border it always had");
        assertFalse(white.custom());
        assertTrue(white.wantedButUnsupported(),
                "the unserved colour is named, not silently dropped");
    }

    @Test
    void nonFiniteComponentsResolveToZeroBeforeAnyDecision() {
        for (boolean featureEnabled : new boolean[] {true, false}) {
            SamplerBorderColor.Resolved resolved = SamplerBorderColor.resolve(
                    Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN,
                    featureEnabled);
            assertEquals(SamplerBorderColor.VK_BORDER_COLOR_FLOAT_TRANSPARENT_BLACK,
                    resolved.borderColor(),
                    "a colour with no finite component is transparent black, not a custom colour");
            assertFalse(resolved.custom(),
                    "no NaN or infinity may reach the custom border colour chain");
            assertFalse(resolved.wantedButUnsupported(),
                    "nothing finite was asked for, so nothing went unserved");
        }

        SamplerBorderColor.Resolved mixed = SamplerBorderColor.resolve(
                Float.NaN, 0.5f, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, true);
        assertTrue(mixed.custom(), "the finite component is still a colour to serve");
        assertEquals(0.0f, mixed.red());
        assertEquals(0.5f, mixed.green());
        assertEquals(0.0f, mixed.blue());
        assertEquals(0.0f, mixed.alpha());

        SamplerBorderColor.Resolved mixedUnsupported = SamplerBorderColor.resolve(
                Float.NaN, 0.5f, Float.POSITIVE_INFINITY, 0.0f, false);
        assertFalse(mixedUnsupported.custom());
        assertTrue(mixedUnsupported.wantedButUnsupported(),
                "the finite component was wanted even though its neighbours were not finite");
    }

    @Test
    void enumValuesAreTheSpecLiterals() {
        assertEquals(0x1004, SamplerBorderColor.GL_TEXTURE_BORDER_COLOR);
        assertEquals(0, SamplerBorderColor.VK_BORDER_COLOR_FLOAT_TRANSPARENT_BLACK);
        assertEquals(1000287003, SamplerBorderColor.VK_BORDER_COLOR_FLOAT_CUSTOM_EXT);
    }

    @Test
    void unsupportedColoursAreCountedForTheCensus() {
        long before = SamplerBorderColor.wantedButUnsupported();
        SamplerBorderColor.noteWantedButUnsupported();
        assertEquals(before + 1, SamplerBorderColor.wantedButUnsupported());
    }
}

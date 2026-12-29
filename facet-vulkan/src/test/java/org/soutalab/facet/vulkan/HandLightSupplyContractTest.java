package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * #2761 host feeder: the public bridge the forge122 host supplies through.
 * Executes the production bridge and the payload seat's supply: the levels
 * land as given, and a supply with no directives (no active pack) restores
 * the era-default flags instead of leaving a previous pack's flags behind.
 * The directives-carrying half is executed by
 * {@code HandLightSupplyDirectivesContractTest} in the shaderpack package,
 * where a {@code PackDirectives} can be constructed.
 */
final class HandLightSupplyContractTest {

    @Test
    void supplyLandsLevelsAndEraDefaultsWithoutDirectives() {
        HandLightSupply.supply(15, 3, null);

        assertEquals(15, HandLightSupply.suppliedMainHandLightLevel());
        assertEquals(3, HandLightSupply.suppliedOffHandLightLevel());
        assertTrue(HandLightSupply.suppliedDynamicHandLight(),
                "no pack means the era default: dynamic hand light on");
        assertTrue(HandLightSupply.suppliedOldHandLight(),
                "no pack means the era default: main-hand model");
    }

    @Test
    void aLaterSupplyReplacesTheLevels() {
        HandLightSupply.supply(15, 15, null);
        HandLightSupply.supply(0, 0, null);

        assertEquals(0, HandLightSupply.suppliedMainHandLightLevel());
        assertEquals(0, HandLightSupply.suppliedOffHandLightLevel());
    }
}

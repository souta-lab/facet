package org.soutalab.facet.forge;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;

/**
 * #2761 host feeder: the forge122 side of the hand-light supply.
 *
 * <p>Structural pin (AGENTS.md): the feeder seat is a mixin injection that
 * only runs inside the game, so its shape is the contract. The behavioural
 * half - the payload actually brightening with a held torch - is the
 * acceptance leg's matter (four arms, design §5). The pins hold: (1) the
 * supply is called from the hand pass' HEAD injection, beside the existing
 * lightmap seed, so it lands after the frame feed and before any
 * hand-bracket draw; (2) the levels are read through the one held-light
 * seat ({@code ShaderFrameStateFeeder.heldBlockLight}) under the
 * dynamic-light service's current policy, for both hands; (3) the
 * directives are the active pack's, via
 * {@code ShaderPackAccess.activePackDirectives()}; (4) the supply goes
 * through the vulkan module's public bridge {@code HandLightSupply} - the
 * payload seat stays the only reader of the directive getters, and no
 * second supply seat exists in the feeder or the runtime access class.
 */
class HandLightFeederSeatPinTest {

    private static final String MIXIN =
            "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/EntityRendererMixin.java";
    private static final String FEEDER =
            "forge122/src/main/java/org/soutalab/facet/forge/ShaderFrameStateFeeder.java";
    private static final String ACCESS =
            "forge122/src/main/java/org/soutalab/facet/forge/ui/ShaderPackAccess.java";

    private static String source(String repoRelative) throws Exception {
        return Files.readString(findRepoFile(repoRelative, "../" + repoRelative))
                .replace("\r\n", "\n");
    }

    private static Path findRepoFile(String direct, String fromModule) {
        Path directPath = Paths.get(direct);
        if (Files.exists(directPath)) {
            return directPath;
        }
        Path modulePath = Paths.get(fromModule);
        if (Files.exists(modulePath)) {
            return modulePath;
        }
        return directPath;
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
    void theHandPassHeadSuppliesBothHandsAndTheActiveDirectives() throws Exception {
        String mixin = source(MIXIN);
        String head = bodyBetween(mixin,
                "private void facet$handPassTimedBegin",
                "private static void facet$seedHandLightmapFromPlayer");
        assertTrue(head.contains("facet$supplyHandLightToPayload()"),
                "the hand pass HEAD injection supplies the hand light beside the seed");

        String supply = bodyBetween(mixin,
                "private static void facet$supplyHandLightToPayload()",
                "@Inject(method = \"func_78476_b\", at = @At(\"RETURN\"), require = 0)");
        assertTrue(supply.contains("ShaderFrameStateFeeder.heldBlockLight("),
                "levels are read through the one held-light seat");
        assertTrue(supply.contains("player.getHeldItemMainhand()"),
                "the main hand is supplied");
        assertTrue(supply.contains("player.getHeldItemOffhand()"),
                "the off hand is supplied");
        assertTrue(supply.contains("MinecraftDynamicLightService.currentPolicy()"),
                "the levels are valued under the dynamic-light service's current policy");
        assertTrue(supply.contains("ShaderPackAccess.activePackDirectives()"),
                "the active pack's directives are supplied");
        assertTrue(supply.contains("HandLightSupply.supply(mainLevel, offLevel,"),
                "the supply goes through the vulkan bridge to the payload seat");
    }

    @Test
    void noSecondSupplySeatExists() throws Exception {
        assertTrue(!source(FEEDER).contains("HandLightSupply"),
                "the frame feeder must not grow a second hand-light supply seat");
        assertTrue(!source(ACCESS).contains("HandLightSupply"),
                "the pack access bridge must not grow a second hand-light supply seat");
    }
}

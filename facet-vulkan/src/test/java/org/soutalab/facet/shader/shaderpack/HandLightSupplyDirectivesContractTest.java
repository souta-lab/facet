package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.common.collect.ImmutableList;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;
import org.soutalab.facet.vulkan.HandLightSupply;

/**
 * #2761 host feeder, directives half: executes the production bridge with a
 * real parsed {@link PackDirectives}. The supplied levels land as given and
 * the seat's flags follow the pack's {@code dynamicHandLight} /
 * {@code oldHandLight} declarations; a following supply with no directives
 * restores the era defaults. Lives in this package because that is where a
 * {@code PackDirectives} can be constructed (its constructors are
 * package-private).
 */
class HandLightSupplyDirectivesContractTest {

    private static PackDirectives directives(Path tempDir, String properties) throws IOException {
        IncludeGraph graph = new IncludeGraph(tempDir, ImmutableList.of());
        ShaderProperties parsed = new ShaderProperties(properties,
                new ShaderPackOptions(graph, Map.of()), List.of(), () -> false);
        return new PackDirectives(
                PackRenderTargetDirectives.BASELINE_SUPPORTED_RENDER_TARGETS, parsed);
    }

    @Test
    void supplyCarriesThePacksFlags(@TempDir Path tempDir) throws IOException {
        PackDirectives pack = directives(tempDir, """
                dynamicHandLight = false
                oldHandLight = false
                """);

        HandLightSupply.supply(9, 15, pack);

        assertEquals(9, HandLightSupply.suppliedMainHandLightLevel());
        assertEquals(15, HandLightSupply.suppliedOffHandLightLevel());
        assertFalse(HandLightSupply.suppliedDynamicHandLight(),
                "the pack's dynamicHandLight=false must reach the payload seat");
        assertFalse(HandLightSupply.suppliedOldHandLight(),
                "the pack's oldHandLight=false must reach the payload seat");
    }

    @Test
    void supplyWithoutDirectivesRestoresEraDefaults(@TempDir Path tempDir) throws IOException {
        PackDirectives pack = directives(tempDir, """
                dynamicHandLight = false
                oldHandLight = false
                """);
        HandLightSupply.supply(9, 15, pack);

        HandLightSupply.supply(1, 2, null);

        assertEquals(1, HandLightSupply.suppliedMainHandLightLevel());
        assertEquals(2, HandLightSupply.suppliedOffHandLightLevel());
        assertTrue(HandLightSupply.suppliedDynamicHandLight(),
                "removing the pack restores the era default dynamic=true");
        assertTrue(HandLightSupply.suppliedOldHandLight(),
                "removing the pack restores the era default old=true");
    }
}

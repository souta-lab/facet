package org.soutalab.facet.shader.shaderpack.option.menu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.shader.shaderpack.ShaderProperties;
import org.soutalab.facet.shader.shaderpack.include.AbsolutePackPath;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.option.ProfileSet;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;

import com.google.common.collect.ImmutableList;

/**
 * The container froze a null profile set unchecked: construction
 * succeeded and the null only died unnamed when the element factory
 * size-checked it for a {@code <profile>} row, while null properties
 * or options died unnamed on first dereference. The pack only ever
 * passes its real properties and options with a
 * {@code ProfileSet.fromTree} result, so each null is refused by name.
 */
class OptionMenuContainerFrozenEntryContractTest {

    private static final String SOURCE = """
            #define BLOOM
            #ifdef BLOOM
            #endif
            void main() {}
            """;

    private record Parts(ShaderProperties properties, ShaderPackOptions options, ProfileSet profiles) {
    }

    private static Parts parts(Path root) throws IOException {
        Path shaders = root.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("composite.fsh"), SOURCE);
        IncludeGraph graph = new IncludeGraph(root,
                ImmutableList.of(AbsolutePackPath.fromAbsolutePath("/shaders/composite.fsh")));
        ShaderPackOptions options = new ShaderPackOptions(graph, Map.of());
        ShaderProperties properties = new ShaderProperties("screen=BLOOM\n", options, List.of(), () -> false);
        return new Parts(properties, options, new ProfileSet(new LinkedHashMap<>()));
    }

    @Test
    void nullProfilesRefusedByName(@TempDir Path root) throws IOException {
        Parts parts = parts(root);

        NullPointerException error = assertThrows(NullPointerException.class,
                () -> new OptionMenuContainer(parts.properties(), parts.options(), null));

        assertEquals("profiles", error.getMessage());
    }

    @Test
    void nullShaderPropertiesRefusedByName(@TempDir Path root) throws IOException {
        Parts parts = parts(root);

        NullPointerException error = assertThrows(NullPointerException.class,
                () -> new OptionMenuContainer(null, parts.options(), parts.profiles()));

        assertEquals("shaderProperties", error.getMessage());
    }

    @Test
    void nullShaderPackOptionsRefusedByName(@TempDir Path root) throws IOException {
        Parts parts = parts(root);

        NullPointerException error = assertThrows(NullPointerException.class,
                () -> new OptionMenuContainer(parts.properties(), null, parts.profiles()));

        assertEquals("shaderPackOptions", error.getMessage());
    }

    @Test
    void realPartsBuildContainer(@TempDir Path root) throws IOException {
        Parts parts = parts(root);

        OptionMenuContainer container = new OptionMenuContainer(
                parts.properties(), parts.options(), parts.profiles());

        assertSame(parts.profiles(), container.getProfiles());
        assertNotNull(container.mainScreen);
        assertEquals(List.of(), container.danglingLinkTargets);
    }
}

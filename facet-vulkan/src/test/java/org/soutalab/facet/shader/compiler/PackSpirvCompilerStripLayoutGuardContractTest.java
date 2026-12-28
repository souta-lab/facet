package org.soutalab.facet.shader.compiler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * Perf seat 434 (#1822), second-round audit: both output-strip passes ran
 * whole-source regex scans (the vertex pass ran two) even on a source with
 * no {@code layout} at all, which neither pattern can match. A
 * {@code contains("layout")} guard now returns the same null first. Every
 * ruling after the guard is unchanged: dead fragment locations demote,
 * dual-source/array/block outputs stay, required/array/matrix vertex
 * varyings stay, an output block refuses the vertex strip, and an
 * overflowing location still throws from the group parse.
 */
class PackSpirvCompilerStripLayoutGuardContractTest {

    @Test
    void sourceWithoutLayoutReturnsNullFromBothPasses() {
        String noLayout = "#version 450\nout vec4 color;\nvoid main() { color = vec4(1.0); }\n";
        assertNull(PackSpirvCompiler.stripDeadFragOutputs(noLayout, Set.of(0)));
        assertNull(PackSpirvCompiler.stripVertOutputsForDepthPrepass(noLayout, Set.of()));
        // Near misses and the wrong case are still no match, as the
        // case-sensitive patterns ruled before.
        String nearMiss = "LAYOUT(location = 0) out vec4 a;\nlayou out vec4 b;\n";
        assertNull(PackSpirvCompiler.stripDeadFragOutputs(nearMiss, Set.of(0)));
        assertNull(PackSpirvCompiler.stripVertOutputsForDepthPrepass(nearMiss, Set.of()));
        assertNull(PackSpirvCompiler.stripDeadFragOutputs(null, Set.of(0)));
        assertNull(PackSpirvCompiler.stripVertOutputsForDepthPrepass(null, null));
        assertNull(PackSpirvCompiler.stripDeadFragOutputs("", Set.of(0)));
        assertNull(PackSpirvCompiler.stripVertOutputsForDepthPrepass("", null));
    }

    @Test
    void layoutPresentRulingsAreUnchanged() {
        assertEquals("#version 450\nvec4 out1;\nvoid main() {}\n",
                PackSpirvCompiler.stripDeadFragOutputs(
                        "#version 450\nlayout(location = 1) out vec4 out1;\nvoid main() {}\n",
                        Set.of(1)));
        assertEquals("#version 450\nvec3 vNormal;\nvoid main() {}\n",
                PackSpirvCompiler.stripVertOutputsForDepthPrepass(
                        "#version 450\nlayout(location = 0) out vec3 vNormal;\nvoid main() {}\n",
                        Set.of()));
        // Conservative forms stay, and nothing stripped is still null.
        assertNull(PackSpirvCompiler.stripDeadFragOutputs(
                "layout(location = 2, index = 1) out vec4 dual;\n", Set.of(2)));
        assertNull(PackSpirvCompiler.stripDeadFragOutputs(
                "layout(location = 3) out vec4 arr[2];\n", Set.of(3)));
        assertNull(PackSpirvCompiler.stripVertOutputsForDepthPrepass(
                "layout(location = 0) out Block { vec3 n; } v;\n", Set.of()));
        String vertex = "layout(location = 0) out vec3 n;\nlayout(location = 4) out mat4 m;\n";
        String stripped = PackSpirvCompiler.stripVertOutputsForDepthPrepass(vertex, Set.of(6));
        assertTrue(stripped.contains("vec3 n;"), stripped);
        assertTrue(stripped.contains("layout(location = 4) out mat4 m;"), stripped);
        // The word layout alone, with no matching declaration, is null.
        assertNull(PackSpirvCompiler.stripDeadFragOutputs(
                "// layout\nvoid main() {}\n", Set.of(0)));
        assertNull(PackSpirvCompiler.stripVertOutputsForDepthPrepass(
                "// layout\nvoid main() {}\n", Set.of()));
    }

    @Test
    void overflowingLocationStillThrowsAsBefore() {
        String huge = "layout(location = 99999999999999999999) out vec4 a;\n";
        assertThrows(NumberFormatException.class,
                () -> PackSpirvCompiler.stripDeadFragOutputs(huge, Set.of(0)));
        assertThrows(NumberFormatException.class,
                () -> PackSpirvCompiler.stripVertOutputsForDepthPrepass(huge, Set.of()));
    }
}

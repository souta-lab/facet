package org.soutalab.facet.shader.transform;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Contract for the indexOf keyword scan in
 * {@link ShaderTransformer#getRequiredVersion} (second-round perf fix for
 * seat 430 under #1822). The scan replaces the keyword-alternation regex
 * with an intrinsic {@code indexOf} per supported keyword, highest
 * requirement first, so the boundary rulings are the regex's, unchanged:
 * a keyword needs a word boundary on the left, an image keyword matches
 * by prefix, every other keyword needs the boundary on the right too,
 * and word characters are the regex {@code \w} set {@code [a-zA-Z0-9_]}
 * - a non-ASCII neighbour is a boundary, a digit or underscore is not.
 */
class ShaderTransformerRequiredVersionIndexOfContractTest {

    @AfterEach
    void restoreDefaultCaps() {
        PackCompilerCapabilities.setActive(PackCompilerCapabilities.DEFAULT_VULKAN_13);
    }

    private static int required(String source, int declared) {
        return ShaderTransformer.getRequiredVersion(source, declared);
    }

    @Test
    void keywordsAtTheSourceEdgesHoist() {
        PackCompilerCapabilities.setActive(PackCompilerCapabilities.DEFAULT_VULKAN_13);
        assertEquals(130, required("uint", 120));
        assertEquals(130, required("x; flat", 120));
        assertEquals(430, required("std430", 330));
        assertEquals(420, required("iimage2D", 330));
    }

    @Test
    void digitAndUnderscoreNeighboursBlockTheBoundary() {
        PackCompilerCapabilities.setActive(PackCompilerCapabilities.DEFAULT_VULKAN_13);
        assertEquals(120, required("9uint a; uint9 b; _uint c; uint_ d;", 120));
        assertEquals(330, required("int std430x; int xstd430; int my_std430;", 330));
        assertEquals(330, required("vec4 c = ximageLoad(img, p);", 330));
    }

    @Test
    void nonAsciiNeighboursAreBoundaries() {
        PackCompilerCapabilities.setActive(PackCompilerCapabilities.DEFAULT_VULKAN_13);
        assertEquals(130, required("éuint a;", 120));
        assertEquals(130, required("uinté a;", 120));
        assertEquals(420, required("éiimage2D img;", 330));
    }

    @Test
    void imagePrefixAndLookalikeThenRealKeyword() {
        PackCompilerCapabilities.setActive(PackCompilerCapabilities.DEFAULT_VULKAN_13);
        assertEquals(420, required("uniform uimage3D img;", 330));
        assertEquals(420, required("uniform iimage img;", 330));
        assertEquals(130, required("uintx a; xuint b; uint c;", 120));
        assertEquals(430, required("std4300 a; layout(std430) buffer B { float v[]; };", 330));
    }

    @Test
    void declaredBetweenFloorsOnlySearchesAboveIt() {
        PackCompilerCapabilities.setActive(PackCompilerCapabilities.DEFAULT_VULKAN_13);
        assertEquals(200, required("uint x; flat float y;", 200));
        assertEquals(420, required("uint x; uniform iimage2D img;", 200));
        assertEquals(430, required("layout(std430) buffer B { float v[]; };", 420));
        assertEquals(420, required("uniform iimage2D img;", 420));
    }
}

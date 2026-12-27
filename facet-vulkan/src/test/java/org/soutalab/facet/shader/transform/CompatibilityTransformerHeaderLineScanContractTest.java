package org.soutalab.facet.shader.transform;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code headerBlockEnd} cut every post-#version line out of the source
 * with {@code substring} and then copied it again in {@code asciiTrim},
 * only to test whether the trimmed line was blank, a {@code //} comment
 * or an {@code #extension} directive. The trimmed bounds are now scanned
 * in place in the source. The ruling is unchanged, including the prefix
 * shapes: a line starting {@code #extension} with no following space
 * still extends the header, a lone {@code /} or a short
 * {@code #extensio} still ends it, and control or em-space pads still
 * end it because only ASCII whitespace trims.
 */
class CompatibilityTransformerHeaderLineScanContractTest {

    private static String fragment(String headerLines) {
        return "#version 330 core\n" + headerLines
                + "uniform float worldTime;\n"
                + "void main() {\n"
                + "    float cloud_movement = (worldTime + mod(worldDay, 100) * 24000) / 24 * Cloud_Speed;\n"
                + "}\n";
    }

    private static boolean uniformBelow(String header, String marker) {
        String patched = CompatibilityTransformer.patchCloudMovementTime(fragment(header));
        int uniform = patched.indexOf("uniform float iris_worldTimeSmooth;");
        assertTrue(uniform >= 0, patched);
        return uniform > patched.indexOf(marker);
    }

    @Test
    void blankCommentAndExtensionLinesStillExtendTheHeader() {
        for (String header : new String[] {
                "#extension GL_ARB_shader_image_load_store : enable\n",
                "  #extension GL_ARB_shader_image_load_store : enable \t\r\n",
                "\t// note\n#extension GL_ARB_shader_image_load_store : enable\n",
                "//\n#extension GL_ARB_shader_image_load_store : enable\n",
                " \t \n#extension GL_ARB_shader_image_load_store : enable\n",
                "#extensionX\n#extension GL_ARB_shader_image_load_store : enable\n"}) {
            assertTrue(uniformBelow(header, "#extension"), header);
        }
    }

    @Test
    void nearMissAndPaddedLinesStillEndTheHeader() {
        for (String header : new String[] {
                "/ note\n#extension GL_ARB_shader_image_load_store : enable\n",
                "#extensio\n#extension GL_ARB_shader_image_load_store : enable\n",
                "\u0001#extension GL_ARB_shader_image_load_store : enable\n",
                "\u2003#extension GL_ARB_shader_image_load_store : enable\n",
                "\u0001// note\n#extension GL_ARB_shader_image_load_store : enable\n"}) {
            assertTrue(!uniformBelow(header, "#extension"), header);
        }
    }

    @Test
    void plainFragmentStillLandsDirectlyAfterVersion() {
        String patched = CompatibilityTransformer.patchCloudMovementTime(fragment(""));
        assertTrue(patched.contains("#version 330 core\nuniform float iris_worldTimeSmooth;"), patched);
    }
}

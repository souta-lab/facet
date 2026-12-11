package org.soutalab.facet.glcompat.capture;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import org.soutalab.facet.glcompat.backend.DirectGlShaderCompiler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The honest-advertisement contract for the image-unit surface (issue #437): the Lane 3
 * compiler refuses every program that names a storage image, so the context advertises no
 * image extension and zero image units - whatever the binding ledger's size. The pins run
 * through the public query path ({@link DirectGlCaptureEntry#getInteger}), and the refusal
 * itself is executed through both compile paths (issue #451 conversion: it was a
 * source-string pin) so the advertisement and the refusal cannot drift apart silently:
 * wiring storage images into the pipeline must move both.
 */
class GlCapsHonestyContractTest {

    @BeforeEach
    void install() throws Exception {
        var ctor = DirectGlCaptureEntry.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        Field installed = DirectGlCaptureEntry.class.getDeclaredField("installed");
        installed.setAccessible(true);
        installed.set(null, ctor.newInstance());
    }

    @AfterEach
    void uninstall() throws Exception {
        Field installed = DirectGlCaptureEntry.class.getDeclaredField("installed");
        installed.setAccessible(true);
        installed.set(null, null);
        GlContextTerms.resetForTest();
    }

    @Test
    void compilerRefusesStorageImagesInBothCompilePaths() {
        String refusal = "storage images are unsupported by the Lane 3 pipeline layout";
        var graphics = DirectGlShaderCompiler.compileProgram(
                """
                #version 120
                void main() { gl_Position = ftransform(); }
                """,
                """
                #version 430
                layout(rgba8) uniform image2D dest;
                layout(location = 0) out vec4 color;
                void main() { color = imageLoad(dest, ivec2(0)); }
                """);
        assertFalse(graphics.ok(), "the graphics compile path refuses storage images");
        assertEquals(refusal, graphics.failure(),
                "the graphics refusal names the unsupported storage image, not a translation failure");
        var compute = DirectGlShaderCompiler.compileCompute(
                """
                #version 430
                layout(local_size_x = 1) in;
                layout(rgba8) uniform image2D dest;
                void main() { imageStore(dest, ivec2(0), vec4(1.0)); }
                """);
        assertFalse(compute.ok(), "the compute compile path refuses storage images too");
        assertEquals(refusal, compute.failure(),
                "the compute refusal names the unsupported storage image, not a translation failure");
    }

    @Test
    void maxImageUnitsAnswersTheServedCount() {
        assertEquals(0, DirectGlCaptureEntry.IMAGE_UNITS_SERVED,
                "no image unit is consumable while the compiler refuses storage images");
        assertEquals(DirectGlCaptureEntry.IMAGE_UNITS_SERVED, DirectGlCaptureEntry.getInteger(0x8F38),
                "GL_MAX_IMAGE_UNITS answers the served count, not the binding ledger size (32)");
    }

    @Test
    void numExtensionsIsTheWhitelistCount() {
        assertEquals(DirectGlCaptureEntry.advertisedExtensions().size(),
                DirectGlCaptureEntry.getInteger(0x821D),
                "GL_NUM_EXTENSIONS counts the whitelist the capability flags claim");
        assertTrue(DirectGlCaptureEntry.advertisedExtensionsString()
                        .contains("GL_EXT_framebuffer_object"),
                "the extension string names the framebuffer-object whitelist entry VoxelMap gates on");
    }

    @Test
    void combinedImageUnitsAndFragmentOutputsIsItsOwnLimit() {
        // Issue #438: 0x8F39 is GL_MAX_COMBINED_IMAGE_UNITS_AND_FRAGMENT_OUTPUTS, not a
        // spelling of the combined texture count - that count is 0x8B4D and is unchanged.
        assertEquals(DirectGlCaptureEntry.COMBINED_IMAGE_UNITS_AND_FRAGMENT_OUTPUTS,
                DirectGlCaptureEntry.getInteger(0x8F39));
        assertEquals(8, DirectGlCaptureEntry.getInteger(0x8F39),
                "0 image units served + 8 writable fragment outputs");
        assertEquals(64, DirectGlCaptureEntry.getInteger(0x8B4D),
                "GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS was already correct and does not move");
    }

    @Test
    void profileMaskClaimsTheCompatibilityBit() {
        // Issue #438: a 3.3 compatibility context must report
        // GL_CONTEXT_COMPATIBILITY_PROFILE_BIT; the mask used to fall through to 0.
        assertEquals(GlContextTerms.COMPATIBILITY_PROFILE_BIT, DirectGlCaptureEntry.getInteger(0x9126),
                "GL_CONTEXT_PROFILE_MASK under the default (compatibility) terms");
    }

    @Test
    void maxSamplesStaysZeroWhileNoMultisampleIsServed() {
        // Issue #438, recorded rather than "fixed" to the spec minimum: the serving code
        // creates every image single-sample (renderbufferStorageMultisample records the
        // requested count and never honors it), so 4 would advertise MSAA that does not
        // exist. The pin holds the honest 0 until real multisample serving lands.
        assertEquals(0, DirectGlCaptureEntry.getInteger(0x8D57), "GL_MAX_SAMPLES");
        assertEquals(0, DirectGlCaptureEntry.getInteger(0x80A9), "GL_SAMPLES tells the same story");
    }

    @Test
    void majorVersionIntegerPathIsIntact() {
        // 0x821B is GL_MAJOR_VERSION: the hint's string switch no longer mislabels it, and
        // the integer path still answers it from the terms.
        assertEquals(3, DirectGlCaptureEntry.getInteger(0x821B));
        assertEquals(3, DirectGlCaptureEntry.getInteger(0x821C), "GL_MINOR_VERSION");
    }

}
